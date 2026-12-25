package com.andrerinas.openheadunit.utils

import android.Manifest
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException

/** Saves an app-owned report without depending on an OEM's document-picker activity. */
internal object DiagnosticExportStore {
    private const val DEFAULT_LOG_DIRECTORY = "MiAutoLog"

    data class Saved(val uri: Uri, val displayPath: String)

    fun downloadsDirectory(): File =
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    fun defaultDirectory(): File =
        File(Environment.getExternalStorageDirectory(), DEFAULT_LOG_DIRECTORY)

    fun configuredDirectory(context: Context): File =
        resolveDirectory(Settings(context).diagnosticSaveDir)

    fun currentDisplayPath(context: Context): String =
        displayDirectory(configuredDirectory(context))

    fun resolveDirectory(input: String): File {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return defaultDirectory()
        val externalRoot = Environment.getExternalStorageDirectory().absolutePath
        val externalAlias = "/storage/self/primary"
        val absolute = when {
            trimmed == externalAlias -> externalRoot
            trimmed.startsWith("$externalAlias/") ->
                externalRoot + trimmed.removePrefix(externalAlias)
            trimmed.startsWith("/") -> trimmed
            else -> "$externalRoot/${trimmed.trimStart('/')}"
        }
        val file = File(absolute)
        return runCatching { file.canonicalFile }.getOrDefault(file)
    }

    fun displayDirectory(directory: File): String {
        return directory.absolutePath
    }

    /** Validates and persists a user-entered directory. Empty input restores MiAutoLog. */
    fun configureDirectory(context: Context, input: String): Result<File> = runCatching {
        val directory = resolveDirectory(input)
        val mediaStoreManaged = downloadsRelativePath(directory) != null ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && externalRelativePath(directory) != null) ||
            sameDirectory(directory, defaultDirectory()) ||
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !hasLegacyStoragePermission(context))
        if (!mediaStoreManaged) {
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("Cannot create ${displayDirectory(directory)}")
            }
            if (!directory.isDirectory || !directory.canWrite()) {
                throw IOException("Not writable: ${displayDirectory(directory)}")
            }
        }
        val defaultDirectory = defaultDirectory()
        Settings(context).diagnosticSaveDir =
            if (sameDirectory(directory, defaultDirectory)) "" else directory.absolutePath
        directory
    }

    fun saveReport(
        context: Context,
        fileName: String,
        report: (java.io.Writer) -> Unit,
    ): Saved {
        val directory = configuredDirectory(context)
        val relative = downloadsRelativePath(directory)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && relative != null) {
            val uri = saveToDownloads(context.contentResolver, fileName, report, relative)
            val fallback = relative.trim('/') + "/" + fileName
            val saved = savedPath(context.contentResolver, uri, fallback).trimStart('/')
            return Saved(uri, externalDisplayPath(saved))
        }
        var directFailure: Exception? = null
        try {
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("Cannot create ${displayDirectory(directory)}")
            }
            val file = File(directory, fileName)
            file.bufferedWriter(Charsets.UTF_8).use(report)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            return Saved(uri, displayDirectory(directory).trimEnd('/') + "/" + file.name)
        } catch (error: Exception) {
            directFailure = error
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val externalPath = externalRelativePath(directory)
            var mediaStoreFailure: Exception? = null
            if (externalPath != null) {
                try {
                    val uri = saveToMediaStoreFiles(
                        context.contentResolver,
                        externalPath,
                        fileName,
                        report,
                    )
                    val fallback = externalPath.trim('/') + "/" + fileName
                    val saved = savedPath(context.contentResolver, uri, fallback).trimStart('/')
                    return Saved(uri, externalDisplayPath(saved))
                } catch (mediaStoreError: Exception) {
                    mediaStoreFailure = mediaStoreError
                }
            }
            if (sameDirectory(directory, defaultDirectory())) {
                val fallbackRelative =
                    Environment.DIRECTORY_DOWNLOADS + "/" + DEFAULT_LOG_DIRECTORY
                return try {
                    val uri = saveToDownloads(
                        context.contentResolver,
                        fileName,
                        report,
                        fallbackRelative,
                    )
                    val fallback = fallbackRelative + "/" + fileName
                    val saved = savedPath(context.contentResolver, uri, fallback).trimStart('/')
                    Saved(uri, externalDisplayPath(saved))
                } catch (downloadError: Exception) {
                    val reasons = listOfNotNull(
                        directFailure?.message,
                        mediaStoreFailure?.message,
                        downloadError.message,
                    ).joinToString("; ")
                    throw IOException(reasons.ifBlank { "Cannot save report" })
                }
            }
            mediaStoreFailure?.let {
                throw IOException(
                    "${directFailure?.message ?: "Direct write failed"}; MediaStore: ${it.message}",
                )
            }
        }
        throw directFailure ?: IOException("Cannot save report")
    }

    private fun externalDisplayPath(relativePath: String): String =
        Environment.getExternalStorageDirectory().absolutePath.trimEnd('/') +
            "/" + relativePath.trimStart('/')

    private fun sameDirectory(first: File, second: File): Boolean =
        runCatching { first.canonicalFile == second.canonicalFile }
            .getOrDefault(first.absoluteFile == second.absoluteFile)

    private fun downloadsRelativePath(directory: File): String? {
        val base = runCatching { downloadsDirectory().canonicalFile }
            .getOrDefault(downloadsDirectory().absoluteFile)
        val target = runCatching { directory.canonicalFile }
            .getOrDefault(directory.absoluteFile)
        val basePath = base.path.trimEnd('/')
        val targetPath = target.path.trimEnd('/')
        return when {
            targetPath == basePath -> Environment.DIRECTORY_DOWNLOADS
            targetPath.startsWith("$basePath/") -> {
                val subdirectory = targetPath.removePrefix("$basePath/").trim('/')
                if (subdirectory.isEmpty()) Environment.DIRECTORY_DOWNLOADS
                else Environment.DIRECTORY_DOWNLOADS + "/" + subdirectory
            }
            else -> null
        }
    }

    private fun externalRelativePath(directory: File): String? {
        val base = runCatching { Environment.getExternalStorageDirectory().canonicalFile }
            .getOrDefault(Environment.getExternalStorageDirectory().absoluteFile)
        val target = runCatching { directory.canonicalFile }
            .getOrDefault(directory.absoluteFile)
        val basePath = base.path.trimEnd('/')
        if (!target.path.startsWith("$basePath/")) return null
        val relative = target.path.removePrefix("$basePath/").trim('/')
        if (relative.isBlank() || relative == "Android" || relative.startsWith("Android/")) {
            return null
        }
        return relative
    }

    private fun hasLegacyStoragePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED

    @RequiresApi(Build.VERSION_CODES.Q)
    fun saveToDownloads(
        resolver: ContentResolver,
        fileName: String,
        report: (java.io.Writer) -> Unit,
        relativePath: String = Environment.DIRECTORY_DOWNLOADS,
    ): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath.trim('/'))
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Downloads could not create the report")
        try {
            write(resolver, uri, report)
            val published = resolver.update(uri, ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }, null, null)
            if (published != 1) throw IOException("Downloads could not publish the report")
            return uri
        } catch (error: Exception) {
            // Only remove the entry created by this call; never leave a partial report behind.
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    // MediaStore may rename a report when a file with the same timestamp already exists.
    @RequiresApi(Build.VERSION_CODES.Q)
    fun savedPath(resolver: ContentResolver, uri: Uri, fallbackRelative: String): String {
        val columns = arrayOf(MediaStore.Downloads.RELATIVE_PATH, MediaStore.Downloads.DISPLAY_NAME)
        val fallbackFolder = fallbackRelative.substringBeforeLast('/', Environment.DIRECTORY_DOWNLOADS)
            .ifBlank { Environment.DIRECTORY_DOWNLOADS }
        val fallbackName = fallbackRelative.substringAfterLast('/')
        return runCatching {
            resolver.query(uri, columns, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val folder = cursor.getString(0)?.takeIf { it.isNotBlank() } ?: fallbackFolder
                val name = cursor.getString(1) ?: fallbackName
                folder.trimEnd('/') + "/" + name
            }
        }.getOrNull() ?: (fallbackFolder.trimEnd('/') + "/" + fallbackName)
    }

    fun write(resolver: ContentResolver, uri: Uri, report: (java.io.Writer) -> Unit) {
        val stream = resolver.openOutputStream(uri, "wt")
            ?: throw IOException("Report destination is unavailable")
        stream.bufferedWriter(Charsets.UTF_8).use(report)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveToMediaStoreFiles(
        resolver: ContentResolver,
        relativePath: String,
        fileName: String,
        report: (java.io.Writer) -> Unit,
    ): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath.trim('/') + "/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values)
            ?: throw IOException("MediaStore could not create $relativePath/$fileName")
        try {
            write(resolver, uri, report)
            val published = resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            if (published != 1) throw IOException("MediaStore could not publish $relativePath/$fileName")
            return uri
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }
}
