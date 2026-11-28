package dev.doona.android.data.settings

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.core.FileStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File

interface DropNoticeSettings {
    val notifyOnDrop: Flow<Boolean>

    suspend fun setNotifyOnDrop(enabled: Boolean)
}

enum class ThemeMode { System, Light, Dark }

enum class ThemeAccent { Default, Blue, Purple, Orange, Pink }

data class ThemeAppearance(val mode: ThemeMode, val followWallpaper: Boolean, val accent: ThemeAccent)

/** App preferences only; the engine still owns the subscriptions and the platform owns app locales. */
class AppSettings internal constructor(private val store: DataStore<Preferences>) : DropNoticeSettings {
    override val notifyOnDrop = preference { it[NOTIFY_ON_DROP] ?: true }
    val themeMode = preference(::mode)
    val appearance = preference { prefs ->
        val name = prefs[ACCENT]
        val accent = ThemeAccent.entries.firstOrNull { it.name == name } ?: ThemeAccent.Default
        ThemeAppearance(mode(prefs), prefs[FOLLOW_WALLPAPER] ?: false, accent)
    }

    /** More core threads for more throughput over several flows, at the cost of CPU and power; read when the core opens. */
    val performanceMode = preference { it[PERFORMANCE_MODE] ?: false }

    /** Whether doona has asked for the notification permission, explained or not: it asks once, after a connection. */
    val notifyAsked = preference { it[NOTIFY_ASKED] ?: false }

    private fun <T> preference(read: (Preferences) -> T): Flow<T> = store.data.map(read).distinctUntilChanged()

    private suspend fun <T> set(key: Preferences.Key<T>, value: T) {
        store.edit { it[key] = value }
    }

    override suspend fun setNotifyOnDrop(enabled: Boolean) = set(NOTIFY_ON_DROP, enabled)

    /** Stores 主題's three choices in one edit, so [appearance] never shows a mix of the old and the new. */
    suspend fun setAppearance(appearance: ThemeAppearance) {
        store.edit {
            it[THEME_MODE] = appearance.mode.name
            it[FOLLOW_WALLPAPER] = appearance.followWallpaper
            it[ACCENT] = appearance.accent.name
        }
    }

    suspend fun setPerformanceMode(enabled: Boolean) = set(PERFORMANCE_MODE, enabled)

    suspend fun recordNotifyAsked() = set(NOTIFY_ASKED, true)

    companion object {
        private val NOTIFY_ON_DROP = booleanPreferencesKey("notify_on_drop")
        private val THEME_MODE = stringPreferencesKey("theme_mode")
        private val FOLLOW_WALLPAPER = booleanPreferencesKey("follow_wallpaper")
        private val ACCENT = stringPreferencesKey("accent")
        private val PERFORMANCE_MODE = booleanPreferencesKey("performance_mode")
        private val NOTIFY_ASKED = booleanPreferencesKey("notify_asked")

        private var instance: AppSettings? = null
        private var owner: Context? = null

        /**
         * The settings of [context]'s application, one instance for it. Keyed by the application, so a new one, as
         * each Robolectric test makes over its own files, gets its own store rather than the first test's.
         */
        @Synchronized
        fun get(context: Context): AppSettings {
            val app = context.applicationContext
            instance?.takeIf { owner === app }?.let { return it }
            return AppSettings(store { app.preferencesDataStoreFile("app_settings") }).also {
                owner = app
                instance = it
            }
        }

        /** Makes [settings] the ones [get] returns for [context]'s application; tests give a store of their own. */
        @VisibleForTesting
        @Synchronized
        internal fun use(context: Context, settings: AppSettings) {
            owner = context.applicationContext
            instance = settings
        }

        internal fun store(scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()), file: () -> File): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                storage = FileStorage(PreferencesFileSerializer, produceFile = file),
                scope = scope,
            )

        private fun mode(prefs: Preferences): ThemeMode {
            val name = prefs[THEME_MODE]
            return ThemeMode.entries.firstOrNull { it.name == name } ?: ThemeMode.System
        }
    }
}
