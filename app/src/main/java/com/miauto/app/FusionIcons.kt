package com.miauto.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.ucar.vehiclesdk.UCarAdapter
import com.ucar.vehiclesdk.UCarCommon
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun fusionKey(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).take(16).joinToString("") { "%02x".format(it) }

/** All file and SDK access runs on IO. A bad icon must never block app launch. */
internal class FusionIcons(cache: File) {
    private val dir = File(cache, "fusion-icons")

    private fun decode(bytes: ByteArray): Bitmap? {
        if (bytes.size !in 1..1_048_576) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth !in 1..4096 || options.outHeight !in 1..4096) return null
        options.inJustDecodeBounds = false
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 256)
            options.inSampleSize *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    fun mobileDevice(adapter: UCarAdapter, phone: String): Pair<String, Bitmap?> {
        val device = runCatching { adapter.getMobileDevice(phone) }.getOrNull()
        val name = device?.productName?.trim().orEmpty()
        val icon = device?.productIcon?.let { runCatching { decode(it) }.getOrNull() }
        return name to icon
    }

    suspend fun load(adapter: UCarAdapter, phone: String, apps: List<PhoneApp>,
                     publish: (Map<Int, Bitmap>) -> Unit) {
        dir.mkdirs()
        val files = apps.associate { it.id to File(dir, fusionKey("$phone|${it.id}|${it.label}")) }
        // Bound decoded memory even if a phone exports hundreds of applications.
        var remaining = 12 * 1024 * 1024
        fun accept(icon: Bitmap): Boolean {
            remaining -= icon.allocationByteCount
            return remaining >= 0
        }
        for (batch in apps.chunked(20)) {
            if (remaining <= 0) break
            currentCoroutineContext().ensureActive()
            val found = mutableMapOf<Int, Bitmap>()
            for (app in batch) {
                val file = files.getValue(app.id)
                if (file.length() in 1..1_048_576 && System.currentTimeMillis() - file.lastModified() in 0..604800000L)
                    runCatching { decode(file.readBytes()) }.getOrNull()?.takeIf(::accept)?.let { found[app.id] = it }
            }
            if (found.isNotEmpty()) publish(found.toMap())
            val missing = batch.map { it.id }.filterNot(found::containsKey)
            if (missing.isEmpty() || remaining <= 0) continue
            currentCoroutineContext().ensureActive()
            val details = try {
                adapter.getAppDetailInfo(phone, missing)?.filterIsInstance<UCarCommon.AppDetailInfo>()
            } catch (_: Exception) { null }
            currentCoroutineContext().ensureActive()
            if (details.isNullOrEmpty()) continue
            val fresh = mutableMapOf<Int, Bitmap>()
            for (detail in details) {
                val id = detail.getGeneraIInfo()?.appId ?: continue
                if (id !in missing) continue
                val bytes = detail.icon ?: continue
                fresh[id] = runCatching { decode(bytes) }.getOrNull()?.takeIf(::accept) ?: continue
                runCatching { files.getValue(id).writeBytes(bytes) }
            }
            if (fresh.isNotEmpty()) publish(fresh)
        }
        var total = 0L
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.forEach {
            total += it.length()
            if (total > 16L * 1024 * 1024) it.delete()
        }
    }
}
