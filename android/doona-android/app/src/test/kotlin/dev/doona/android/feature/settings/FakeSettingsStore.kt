package dev.doona.android.feature.settings

import dev.doona.android.feature.model.RvAppearance
import dev.doona.android.feature.model.RvThemeMode
import kotlinx.coroutines.flow.MutableStateFlow

/** A [SettingsStore] in memory: each set lands in its flow, and [languages] stands for Android's per-app locale list. */
internal class FakeSettingsStore(
    notifyOnDrop: Boolean = true,
    appearance: RvAppearance = RvAppearance(RvThemeMode.System, followWallpaper = false, accent = 0),
    tileAdded: Boolean = true,
    performanceMode: Boolean = false,
    override val shippedGeoDate: String = "2026-11-23",
    var languages: String = "",
) : SettingsStore {
    override val notifyOnDrop = MutableStateFlow(notifyOnDrop)
    override val appearance = MutableStateFlow(appearance)
    override val tileAdded = MutableStateFlow(tileAdded)
    override val performanceMode = MutableStateFlow(performanceMode)
    private val started = performanceMode

    override fun setAppearance(appearance: RvAppearance, saved: (Boolean) -> Unit) {
        this.appearance.value = appearance
        saved(true)
    }

    override fun languageTags(): String = languages

    override fun setLanguageTags(tags: String) {
        languages = tags
    }

    override fun setNotifyOnDrop(enabled: Boolean, saved: (Boolean) -> Unit) {
        notifyOnDrop.value = enabled
        saved(true)
    }

    override suspend fun performanceAtStart(): Boolean = started

    override fun setPerformanceMode(enabled: Boolean, saved: (Boolean) -> Unit) {
        performanceMode.value = enabled
        saved(true)
    }
}
