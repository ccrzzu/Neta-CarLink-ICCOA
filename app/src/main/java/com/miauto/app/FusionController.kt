package com.miauto.app

import com.andrerinas.openheadunit.utils.AppLog
import com.ucar.vehiclesdk.UCarAdapter
import com.ucar.vehiclesdk.UCarCommon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One owner per manager. All session transitions and UI actions are serialized on main. */
class FusionController(context: android.content.Context) {
    private val iconStore = FusionIcons(context.cacheDir)
    private var iconTask: Job? = null
    private val mutable = MutableStateFlow(FusionState())
    val state = mutable.asStateFlow()
    private var session: CoroutineScope? = null
    private var timeout: Job? = null
    private var sdk: UCarAdapter? = null
    private var device = ""
    private var refreshAgain = false
    val waitingForApp get() = state.value.waitingForApp

    fun close() {
        session?.cancel()
        iconTask = null
        timeout = null
        session = null
        sdk = null
        device = ""
        refreshAgain = false
        mutable.value = FusionState()
    }

    fun connect(epoch: Long, mode: Int, phone: String?, adapter: UCarAdapter) {
        if (mode != ProjectionMode.FULL_APP && mode != ProjectionMode.WINDOW_APP) return
        if (state.value.epoch == epoch && session != null) return
        close()
        mutable.value = FusionState(epoch, mode, status = "等待手机标识")
        if (phone.isNullOrBlank()) return
        device = phone
        mutable.value = mutable.value.copy(profile = fusionKey(phone))
        sdk = adapter
        session = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        refresh(epoch)
    }

    fun refresh(epoch: Long) {
        val scope = session ?: return
        val before = state.value
        if (before.epoch != epoch || before.loading || before.pending != null) return
        val adapter = sdk ?: return
        val phone = device
        iconTask?.cancel()
        mutable.value = before.copy(loading = true, status = "正在读取手机应用…")
        scope.launch {
            // SDK waits up to 1 s for the control channel and 3 s for the response.
            val apps = withContext(Dispatchers.IO) {
                try {
                    adapter.getAppList(phone)?.filterIsInstance<UCarCommon.AppGeneralInfo>()?.map {
                        PhoneApp(it.appId, it.label?.trim()?.take(64).orEmpty().ifEmpty { "应用 #${it.appId}" })
                    }
                } catch (e: Exception) {
                    AppLog.w("Fusion list failed: ${e.javaClass.simpleName}")
                    null
                }
            }
            if (session !== scope) return@launch
            mutable.value = state.value.updatedList(apps).copy(icons = emptyMap())
            val entries = mutable.value.apps
            if (entries.isNotEmpty()) {
                iconTask = scope.launch(Dispatchers.IO) {
                    iconStore.load(adapter, phone, entries) { icons ->
                        // Dispatch through this job so refresh/disconnect cancels queued results too.
                        launch(Dispatchers.Main.immediate) {
                            if (session === scope && state.value.epoch == epoch)
                                mutable.value = state.value.copy(icons = state.value.icons + icons)
                        }
                    }
                }
            }
            AppLog.i("Fusion epoch=$epoch count=${apps?.size ?: -1}")
            refreshIfNeeded(epoch)
        }
    }

    fun launchApp(epoch: Long, id: Int) {
        val scope = session ?: return
        val before = state.value
        if (!before.canLaunch(epoch, id)) return
        val adapter = sdk ?: return
        val phone = device
        mutable.value = before.copy(pending = id, status = "等待手机启动应用…")
        timeout = scope.launch {
            val sent = withContext(Dispatchers.IO) {
                ensureActive()
                try { adapter.startApp(phone, id) } catch (_: Exception) { false }
            }
            AppLog.i("Fusion epoch=$epoch startApp id=$id sent=$sent")
            if (sent) delay(6000)
            if (session === scope && state.value.pending == id) {
                mutable.value = state.value.launchFailed(id, sent)
                AppLog.i("Fusion epoch=$epoch app=$id noConfirmation sent=$sent")
                refreshIfNeeded(epoch)
            }
        }
    }

    private fun refreshIfNeeded(epoch: Long) {
        if (refreshAgain && !state.value.loading && state.value.pending == null) {
            refreshAgain = false
            refresh(epoch)
        }
    }

    fun listChanged(epoch: Long, phone: String?) {
        if (epoch != state.value.epoch || phone != device) return
        if (state.value.loading || state.value.pending != null) refreshAgain = true else refresh(epoch)
    }

    fun changed(epoch: Long, phone: String?, id: Int, show: Boolean, width: Int, height: Int, event: String) {
        val before = state.value
        if (epoch != before.epoch || phone != device || !before.enabled) return
        AppLog.i("Fusion epoch=$epoch app=$id show=$show size=${width}x$height state=$event")
        val visible = event == "RESUMED" || event == "STARTED" && (show || before.pending == id)
        if (!visible && event !in listOf("STOPPED", "DESTROYED", "PAUSED")) return
        val next = before.callback(id, visible, event)
        if (next.pending == null) timeout?.cancel()
        mutable.value = next
        refreshIfNeeded(epoch)
    }
}
