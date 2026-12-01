package dev.doona.android.data.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppSettingsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun editsSurviveReopeningTheStore() = runBlocking {
        val file = folder.root.resolve("app_settings.preferences_pb")
        val writer = SupervisorJob()
        try {
            val settings = AppSettings(AppSettings.store(CoroutineScope(writer + Dispatchers.IO)) { file })
            settings.setNotifyOnDrop(false)
            settings.setAppearance(ThemeAppearance(ThemeMode.Light, followWallpaper = true, accent = ThemeAccent.Purple))
            assertFalse(settings.performanceMode.first())
            settings.setPerformanceMode(true)
            assertEquals(ThemeMode.Light, settings.appearance.first().mode)
        } finally {
            writer.cancelAndJoin()
        }
        val reader = SupervisorJob()
        try {
            val settings = AppSettings(AppSettings.store(CoroutineScope(reader + Dispatchers.IO)) { file })
            assertFalse(settings.notifyOnDrop.first())
            assertEquals(ThemeAppearance(ThemeMode.Light, true, ThemeAccent.Purple), settings.appearance.first())
            assertTrue(settings.performanceMode.first())
        } finally {
            reader.cancelAndJoin()
        }
    }
}
