package com.andrerinas.openheadunit.main

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.DiagnosticExportStore
import com.andrerinas.openheadunit.utils.DiagnosticReport
import com.andrerinas.openheadunit.utils.DiagnosticJournal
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
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("reportDate", selectedDate)
        super.onSaveInstanceState(outState)
    }
    private val destination = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) export(uri)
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
                        if (Build.VERSION.SDK_INT >= 29) export() else chooseLocation()
                    }.show()
            }
        }
        view.findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { findNavController().popBackStack() }
        view.findViewById<View>(R.id.save_diagnostic_report).setOnClickListener {
            saveLatest(false)
        }
        view.findViewById<View>(R.id.choose_diagnostic_location).setOnClickListener {
            saveLatest(true)
        }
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
        val label = requireView().findViewById<android.widget.TextView>(R.id.iccoa_quality)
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

    private fun saveLatest(pickLocation: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            selectedDate = withContext(Dispatchers.IO) {
                runCatching { DiagnosticJournal.availableDates().firstOrNull() }.getOrNull()
            }
            if (pickLocation || Build.VERSION.SDK_INT < 29) chooseLocation() else export()
        }
    }

    private fun fileName() = "MiAuto-report-${selectedDate?.let { "$it-" }.orEmpty()}${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"
    private fun chooseLocation() {
        runCatching { destination.launch(fileName()) }.onFailure {
            Toast.makeText(requireContext(), getString(R.string.diagnostic_file_picker_unavailable), Toast.LENGTH_LONG).show()
        }
    }
    private fun export(destination: Uri? = null) {
        if (exporting) return
        exporting = true
        val context = requireContext().applicationContext
        val date = selectedDate
        val fileName = fileName()
        val button = view?.findViewById<MaterialButton>(R.id.save_diagnostic_report)
        button?.apply { isEnabled = false; text = getString(R.string.diagnostic_saving_report) }
        view?.findViewById<View>(R.id.export_diagnostic_day)?.isEnabled = false
        view?.findViewById<View>(R.id.choose_diagnostic_location)?.isEnabled = false
        lifecycleScope.launch {
            val quality = quality() + performance(com.andrerinas.openheadunit.App.provide(context).icocaBridge.manager)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val report: (java.io.Writer) -> Unit = { out ->
                        DiagnosticReport.write(context, date, quality, out)
                    }
                    if (destination != null) {
                        DiagnosticExportStore.write(context.contentResolver, destination, report)
                        destination to null
                    } else {
                        check(Build.VERSION.SDK_INT >= 29)
                        val uri = DiagnosticExportStore.saveToDownloads(context.contentResolver, fileName, report)
                        uri to DiagnosticExportStore.savedPath(context.contentResolver, uri, fileName)
                    }
                }
            }
            exporting = false
            if (!isAdded || view == null) return@launch
            button?.apply { isEnabled = true; text = getString(R.string.save_diagnostic_report) }
            view?.findViewById<View>(R.id.export_diagnostic_day)?.isEnabled = true
            view?.findViewById<View>(R.id.choose_diagnostic_location)?.isEnabled = true
            result.onSuccess { (uri, path) ->
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(getString(R.string.diagnostic_report_saved))
                    .setMessage(path?.let { getString(R.string.diagnostic_download_path, it) }
                        ?: getString(R.string.diagnostic_saved_to_your_selected_location))
                    .setNeutralButton(R.string.diagnostic_open_report) { _, _ ->
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "text/plain")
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
                                putExtra(Intent.EXTRA_STREAM, uri)
                                clipData = android.content.ClipData.newRawUri("Diagnostic report", uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }, getString(R.string.diagnostic_share_diagnostic_report)))
                        }.onFailure { Toast.makeText(requireContext(), getString(R.string.diagnostic_share_manually), Toast.LENGTH_LONG).show() }
                    }.setNegativeButton(getString(R.string.diagnostic_done), null).show()
            }.onFailure {
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(getString(R.string.diagnostic_could_not_save_the_report))
                    .setMessage(getString(R.string.diagnostic_save_failure_hint))
                    .setPositiveButton(getString(R.string.diagnostic_choose_location)) { _, _ -> chooseLocation() }
                    .setNegativeButton(R.string.close, null).show()
            }
        }
    }
}
