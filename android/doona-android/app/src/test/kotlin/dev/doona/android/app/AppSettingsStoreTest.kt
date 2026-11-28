package dev.doona.android.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.ThemeAccent
import dev.doona.android.data.settings.ThemeAppearance
import dev.doona.android.data.settings.ThemeMode
import dev.doona.android.feature.model.RvAppearance
import dev.doona.android.feature.model.RvThemeMode
import dev.doona.android.feature.settings.ThemeViewModel
import dev.doona.android.vpn.QuickTile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

/** 設定's store writes in the app's scope, so a choice the user makes just before leaving a page is still stored. */
@RunWith(AndroidJUnit4::class)
class AppSettingsStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val tile by lazy { QuickTile(QuickTile.store(io) { folder.root.resolve("quick_tile.preferences_pb") }, io) }

    // Unconfined starts each write at once, as the app's main-thread scope does when a page calls from the main thread.
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private val settings: AppSettings by lazy { AppSettings(AppSettings.store(io) { folder.root.resolve("app_settings.preferences_pb") }) }

    private val store: AppSettingsStore by lazy {
        AppSettingsStore(ApplicationProvider.getApplicationContext(), settings, tile, writes)
    }

    @After
    fun stop() {
        writes.cancel()
        io.cancel()
    }

    private fun <T> Flow<T>.reaches(value: T): T = runBlocking { withTimeout(5.seconds) { first { it == value } } }

    @Test
    fun `a theme chosen just before 主題 closes is stored, the last choice last`() {
        val pages = ViewModelStore()
        val viewModel = ViewModelProvider.create(pages, ThemeViewModel.factory(store))[ThemeViewModel::class]
        viewModel.set(RvAppearance(RvThemeMode.Light, followWallpaper = false, accent = 1))
        viewModel.set(RvAppearance(RvThemeMode.Dark, followWallpaper = true, accent = 2))
        // Back at once: the page's view model is cleared, and its scope cancelled, before the edits are written.
        pages.clear()

        val chosen = ThemeAppearance(ThemeMode.Dark, followWallpaper = true, accent = ThemeAccent.entries[2])
        assertEquals(chosen, settings.appearance.reaches(chosen))
    }

    @Test
    fun `the notification and performance switches are stored`() {
        store.setNotifyOnDrop(false)
        store.setPerformanceMode(true)

        assertEquals(false, settings.notifyOnDrop.reaches(false))
        assertEquals(true, settings.performanceMode.reaches(true))
    }

    @Test
    fun `a failed DataStore write reports failure and a second choice persists`() = runBlocking {
        val disk = AppSettings.store(io) { folder.root.resolve("notification.preferences_pb") }
        var refuse = true
        val prefs = object : DataStore<Preferences> by disk {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                if (refuse) throw IOException("write refused")
                return disk.updateData(transform)
            }
        }
        val subject = AppSettingsStore(ApplicationProvider.getApplicationContext(), AppSettings(prefs), tile, writes)
        val previous = subject.notifyOnDrop.first()
        for (success in listOf(false, true)) {
            refuse = !success
            val result = CompletableDeferred<Boolean>()
            subject.setNotifyOnDrop(!previous) { result.complete(it) }
            assertEquals(success, withTimeout(5.seconds) { result.await() })
            assertEquals(if (success) !previous else previous, subject.notifyOnDrop.first())
        }
    }
}
