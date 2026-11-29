package dev.doona.android.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.ThemeAccent
import dev.doona.android.data.settings.ThemeAppearance
import dev.doona.android.data.settings.ThemeMode
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.theme.DoonaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** The activity's theme gives RV parts and the old pages one scheme, light or dark as asked; a change keeps every page's state. */
@RunWith(AndroidJUnit4::class)
class AppThemeTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun stop() = io.cancel()

    @Test
    fun aStoredChangeFadesToTheNewLookKeepingThePagesState() {
        val settings = AppSettings(AppSettings.store(io) { folder.root.resolve("app_settings.preferences_pb") })
        fun store(mode: ThemeMode) = runBlocking { settings.setAppearance(ThemeAppearance(mode, followWallpaper = false, ThemeAccent.Default)) }
        store(ThemeMode.Light)
        val pages = mutableListOf<Any>()
        var rvDark: Boolean? = null
        var oldDark: Boolean? = null
        compose.setContent {
            AppTheme(settings) {
                Box(Modifier.fillMaxSize())
                pages += remember { Any() }
                rvDark = Rv.colors.dark
                oldDark = DoonaTheme.colors.page == Rv.colors.page && Rv.colors.dark
            }
        }
        compose.waitUntil(WAIT_MS) { rvDark == false }
        store(ThemeMode.Dark)
        compose.waitUntil(WAIT_MS) { rvDark == true }
        compose.waitForIdle()
        assertEquals("both layers take the new look together", true, oldDark)
        assertSame("the page under the theme is the same one", pages.first(), pages.last())
    }

    @Test
    fun lightDrawsRvAndTheOldPagesFromOneScheme() = check(dark = false)

    @Test
    fun darkDrawsRvAndTheOldPagesFromOneScheme() = check(dark = true)

    private fun check(dark: Boolean) {
        var rvPage = 0uL
        var oldPage = 0uL
        var materialPage = 0uL
        var rvDark: Boolean? = null
        compose.setContent {
            AppTheme(dark = dark) {
                rvPage = Rv.colors.page.value
                rvDark = Rv.colors.dark
                oldPage = DoonaTheme.colors.page.value
                materialPage = (if (dark) MaterialTheme.colorScheme.surfaceContainerLowest else MaterialTheme.colorScheme.surfaceContainerLow).value
            }
        }
        compose.waitForIdle()
        assertEquals(dark, rvDark)
        assertEquals("the old pages' page colour is RV's", rvPage, oldPage)
        assertEquals("Material's plumbing has the same scheme", rvPage, materialPage)
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
