package com.andrerinas.openheadunit.main

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.DiagnosticExportStore
import com.andrerinas.openheadunit.utils.DiagnosticReport
import com.andrerinas.openheadunit.utils.DiagnosticJournal
import com.andrerinas.openheadunit.utils.DialogUtils
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DiagnosticsFragment : Fragment(R.layout.fragment_diagnostics) {
    private var exporting = false
    private var selectedDate: String? = null
    private var exportAfterStorageGrant = false
    private val storagePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            if (exportAfterStorageGrant) {
                exportAfterStorageGrant = false
                export()
            }
        } else {
            exportAfterStorageGrant = false
            Toast.makeText(
                requireContext(),
                R.string.diagnostic_storage_permission_denied,
                Toast.LENGTH_LONG,
            ).show()
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("reportDate", selectedDate)
        super.onSaveInstanceState(outState)
    }
    override fun onViewCreated(view: View, state: Bundle?) {
        selectedDate = state?.getString("reportDate")
        view.findViewById<View>(R.id.export_diagnostic_day).setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val dates = withContext(Dispatchers.IO) { DiagnosticJournal.availableDates() }
                if (dates.isEmpty()) {
                    Toast.makeText(requireContext(), R.string.no_diagnostic_days, Toast.LENGTH_LONG).show()
                    return@launch
                }
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(R.string.export_diagnostic_day)
                    .setItems(dates.toTypedArray()) { _, index ->
                        selectedDate = dates[index]
                        export()
                    }.show()
            }
        }
        view.findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { findNavController().popBackStack() }
        view.findViewById<View>(R.id.save_diagnostic_report).setOnClickListener {
            saveLatest()
        }
        view.findViewById<View>(R.id.choose_diagnostic_location).setOnClickListener {
            editSaveLocation()
        }
        view.findViewById<View>(R.id.diagnostic_save_location_value).setOnClickListener {
            editSaveLocation()
        }
        updateSaveLocationLabel(view)
    }
    private val processUsage = com.miauto.app.ProcessUsage()
    private val sampling = kotlinx.coroutines.sync.Mutex()

    private suspend fun performance(manager: com.miauto.app.IccoaManager): String {
        val usage = withContext(Dispatchers.IO) {
            sampling.withLock { processUsage.read() }
        }
        return manager.performance.report(manager, usage)
    }

    @Suppress("DEPRECATION")
    private suspend fun quality(): String {
        val activity = requireActivity()
        val bridge = com.andrerinas.openheadunit.App.provide(activity).icocaBridge
        val refresh = DisplayDiagnostics.refresh(activity.windowManager.defaultDisplay)
        val request = bridge.manager.quality
        val panel = com.miauto.app.DeviceDisplay.realSizePx(activity)
        val decoder = withContext(Dispatchers.Default) {
            DisplayDiagnostics.decoder(request?.width ?: panel[0], request?.height ?: panel[1])
        }
        val base = bridge.qualityReport(refresh, decoder)
        return base
    }

    private var refreshJob: kotlinx.coroutines.Job? = null

    override fun onResume() {
        super.onResume()
        val root = requireView()
        updateSaveLocationLabel(root)
        val label = root.findViewById<android.widget.TextView>(R.id.iccoa_quality)
        val manager = com.andrerinas.openheadunit.App.provide(requireContext()).icocaBridge.manager
        refreshJob?.cancel()
        refreshJob = viewLifecycleOwner.lifecycleScope.launch {
            label.text = "正在读取车机信息…"
            var lastMode = manager.modeReport()
            var base = quality()
            displayReport(label, base + performance(manager))
            while (isResumed) {
                kotlinx.coroutines.delay(1500)
                val current = manager.modeReport()
                if (lastMode != current) {
                    lastMode = current
                    base = quality()
                }
                displayReport(label, base + performance(manager))
            }
        }
    }

    override fun onPause() {
        refreshJob?.cancel()
        super.onPause()
    }

    private fun displayReport(label: android.widget.TextView, report: String) {
        label.text = android.text.SpannableString(report).apply {
            for (title in listOf("车机硬件", "投屏参数", "投屏模式诊断", "连接诊断", "导航诊断", "投屏性能", "诊断页当前进程")) {
                val start = report.indexOf(title)
                if (start < 0) continue
                val end = start + title.length
                setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, end, 0)
                setSpan(android.text.style.RelativeSizeSpan(1.2f), start, end, 0)
            }
        }
    }

    private fun saveLatest() {
        viewLifecycleOwner.lifecycleScope.launch {
            selectedDate = withContext(Dispatchers.IO) {
                runCatching { DiagnosticJournal.availableDates().firstOrNull() }.getOrNull()
            }
            export()
        }
    }

    private fun fileName() = "MiAuto-report-${selectedDate?.let { "$it-" }.orEmpty()}${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"

    private fun updateSaveLocationLabel(view: View) {
        view.findViewById<TextView>(R.id.diagnostic_save_location_value)?.text = getString(
            R.string.diagnostic_current_save_location,
            DiagnosticExportStore.currentDisplayPath(requireContext()),
        )
    }

    private fun editSaveLocation() {
        val context = requireContext()
        val current = DiagnosticExportStore.currentDisplayPath(context)
        DialogUtils.showTextInputDialogWithMessage(
            context,
            R.string.diagnostic_save_location_title,
            R.string.diagnostic_save_location_hint,
            current,
        ) { input ->
            DiagnosticExportStore.configureDirectory(context, input)
                .onSuccess {
                    view?.let(::updateSaveLocationLabel)
                    Toast.makeText(context, R.string.diagnostic_save_location_changed, Toast.LENGTH_SHORT).show()
                }
                .onFailure {
                    MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
                        .setTitle(R.string.diagnostic_save_location_invalid)
                        .setMessage(getString(R.string.diagnostic_save_location_error, input, it.message ?: ""))
                        .setPositiveButton(android.R.string.ok) { _, _ -> editSaveLocation() }
                        .setNegativeButton(R.string.close, null)
                        .show()
                }
        }
    }

    private fun export() {
        if (exporting) return
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            exportAfterStorageGrant = true
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        exporting = true
        val context = requireContext().applicationContext
        val date = selectedDate
        val fileName = fileName()
        val button = view?.findViewById<MaterialButton>(R.id.save_diagnostic_report)
        val locationLabel = view?.findViewById<View>(R.id.diagnostic_save_location_value)
        button?.apply { isEnabled = false; text = getString(R.string.diagnostic_saving_report) }
        view?.findViewById<View>(R.id.export_diagnostic_day)?.isEnabled = false
        view?.findViewById<View>(R.id.choose_diagnostic_location)?.isEnabled = false
        locationLabel?.apply { isEnabled = false; isClickable = false }
        lifecycleScope.launch {
            val quality = quality() + performance(com.andrerinas.openheadunit.App.provide(context).icocaBridge.manager)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val report: (java.io.Writer) -> Unit = { out ->
                        DiagnosticReport.write(context, date, quality, out)
                    }
                    DiagnosticExportStore.saveReport(context, fileName, report)
                }
            }
            exporting = false
            if (!isAdded || view == null) return@launch
            button?.apply { isEnabled = true; text = getString(R.string.save_diagnostic_report) }
            view?.findViewById<View>(R.id.export_diagnostic_day)?.isEnabled = true
            view?.findViewById<View>(R.id.choose_diagnostic_location)?.isEnabled = true
            locationLabel?.apply { isEnabled = true; isClickable = true }
            result.onSuccess { saved ->
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(getString(R.string.diagnostic_report_saved))
                    .setMessage(getString(R.string.diagnostic_report_saved_to_path, saved.displayPath))
                    .setNeutralButton(R.string.diagnostic_open_report) { _, _ ->
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(saved.uri, "text/plain")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            })
                        }.onFailure {
                            Toast.makeText(context, R.string.diagnostic_no_viewer, Toast.LENGTH_LONG).show()
                        }
                    }
                    .setPositiveButton(R.string.share) { _, _ ->
                        runCatching {
                            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_STREAM, saved.uri)
                                clipData = android.content.ClipData.newRawUri("Diagnostic report", saved.uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }, getString(R.string.diagnostic_share_diagnostic_report)))
                        }.onFailure { Toast.makeText(requireContext(), getString(R.string.diagnostic_share_manually), Toast.LENGTH_LONG).show() }
                    }.setNegativeButton(getString(R.string.diagnostic_done), null).show()
            }.onFailure {
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(getString(R.string.diagnostic_could_not_save_the_report))
                    .setMessage(getString(R.string.diagnostic_save_failure_hint))
                    .setPositiveButton(getString(R.string.diagnostic_choose_location)) { _, _ -> editSaveLocation() }
                    .setNegativeButton(R.string.close, null).show()
            }
        }
    }
}
