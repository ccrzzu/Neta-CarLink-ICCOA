package com.miauto.app

import android.app.Application
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.utils.SettingsBackupManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], manifest = Config.NONE)
class ProjectionModeSettingsTest {
    @Test fun modePersistsAndIsIncludedInBackup() {
        val context = RuntimeEnvironment.getApplication()
        val settings = Settings(context)
        assertEquals(ProjectionMode.CLASSIC, settings.projectionMode)
        settings.projectionMode = ProjectionMode.WINDOW
        assertEquals(ProjectionMode.WINDOW, Settings(context).projectionMode)
        val backup = SettingsBackupManager.exportFromContext(context)
        assertEquals("WINDOW", SettingsBackupManager.parseImportJson(backup).values["iccoa-work-mode"])
        SettingsBackupManager.resetPreferencesToDefaults(context.getSharedPreferences(Settings.PREFS_NAME, 0))
        assertEquals(ProjectionMode.CLASSIC, settings.projectionMode)
    }
}
