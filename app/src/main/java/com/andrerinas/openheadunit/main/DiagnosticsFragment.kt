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
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DiagnosticsFragment : Fragment(R.layout.fragment_diagnostics) {
    private var exporting = false
    private val destination = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) export(uri)
    }
    override fun onViewCreated(view: View, state: Bundle?) {
        view.findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { findNavController().popBackStack() }
        view.findViewById<View>(R.id.save_diagnostic_report).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 29) export() else chooseLocation()
        }
        view.findViewById<View>(R.id.choose_diagnostic_location).setOnClickListener { chooseLocation() }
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
        return bridge.qualityReport(refresh, decoder)
    }

    override fun onResume() {
        super.onResume()
        val label = requireView().findViewById<android.widget.TextView>(R.id.iccoa_quality)
        viewLifecycleOwner.lifecycleScope.launch {
            val report = quality()
            label.text = android.text.SpannableString(report).apply {
                for (title in listOf("车机硬件", "投屏参数", "实际投屏", "连接诊断")) {
                    val start = report.indexOf(title)
                    if (start < 0) continue
                    val end = start + title.length
                    setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, end, 0)
                    setSpan(android.text.style.RelativeSizeSpan(1.2f), start, end, 0)
                }
            }
        }
    }

    private fun fileName() = "DiAuto-report-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"
    private fun chooseLocation() {
        runCatching { destination.launch(fileName()) }.onFailure {
            Toast.makeText(requireContext(), getString(R.string.diagnostic_file_picker_unavailable), Toast.LENGTH_LONG).show()
        }
    }
    private fun export(destination: Uri? = null) {
        if (exporting) return
        exporting = true
        val context = requireContext().applicationContext
        val fileName = fileName()
        val button = view?.findViewById<MaterialButton>(R.id.save_diagnostic_report)
        button?.apply { isEnabled = false; text = getString(R.string.diagnostic_saving_report) }
        view?.findViewById<View>(R.id.choose_diagnostic_location)?.isEnabled = false
        lifecycleScope.launch {
            val quality = quality()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val report = quality + "\n\n" + DiagnosticReport.build(context)
                    if (destination != null) {
                        DiagnosticExportStore.write(context.contentResolver, destination, report)
                        destination
                    } else {
                        check(Build.VERSION.SDK_INT >= 29)
                        DiagnosticExportStore.saveToDownloads(context.contentResolver, fileName, report)
                    }
                }
            }
            exporting = false
            if (!isAdded || view == null) return@launch
            button?.apply { isEnabled = true; text = getString(R.string.save_diagnostic_report) }
            view?.findViewById<View>(R.id.choose_diagnostic_location)?.isEnabled = true
            result.onSuccess { uri ->
                MaterialAlertDialogBuilder(requireContext(), R.style.DarkAlertDialog)
                    .setTitle(getString(R.string.diagnostic_report_saved))
                    .setMessage(if (destination == null) "Downloads/DiAuto/$fileName" else getString(R.string.diagnostic_saved_to_your_selected_location))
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
