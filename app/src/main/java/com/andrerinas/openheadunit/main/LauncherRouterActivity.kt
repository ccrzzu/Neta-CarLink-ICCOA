package com.andrerinas.openheadunit.main

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.icoca.IcocaProjectionActivity
import com.andrerinas.openheadunit.icoca.LauncherReturnPolicy
import com.andrerinas.openheadunit.utils.AppLog

/** Invisible launcher entry that applies the projection/home return rule. */
class LauncherRouterActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        route()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        route()
    }

    private fun route() {
        if (isFinishing || isDestroyed) return
        val manager = App.provide(this).icocaBridge.manager
        val openProjection = LauncherReturnPolicy.shouldOpenProjection(
            sessionActive = manager.isSessionActive,
            projectionForeground = IcocaProjectionActivity.isForeground,
        ) && manager.prepareProjectionReturn()
        val target = if (openProjection) {
            AppLog.i("ICCOA launcher route -> projection")
            Intent(this, IcocaProjectionActivity::class.java)
        } else {
            AppLog.i(
                "ICCOA launcher route -> settings home " +
                    "sessionActive=${manager.isSessionActive} " +
                    "projectionForeground=${IcocaProjectionActivity.isForeground}",
            )
            Intent(this, MainActivity::class.java).putExtra(
                MainActivity.EXTRA_RETURN_TO_MODE_HOME,
                true,
            )
        }
        target.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        startActivity(target)
        finish()
    }
}
