package dev.doona.android.engine.fake

import dev.doona.android.engine.InstalledApp
import dev.doona.android.engine.InstalledApps

/** A fixed list of apps for previews and screenshot tests; [owners] are the uids the fixtures' connections carry. */
class FakeInstalledApps(private val apps: List<InstalledApp> = SAMPLE_APPS, private val owners: Map<Long, InstalledApp> = SAMPLE_OWNERS) : InstalledApps {
    override suspend fun launchable(): List<InstalledApp> = apps

    override fun owner(uid: Long): InstalledApp? = owners[uid]

    companion object {
        val SAMPLE_APPS = listOf(
            InstalledApp("com.android.chrome", "Chrome"),
            InstalledApp("com.android.settings", "Settings"),
            InstalledApp("com.example.calc", "計算機"),
            InstalledApp("com.example.maps", "Maps"),
            InstalledApp("com.google.android.youtube", "YouTube"),
            InstalledApp("org.telegram.messenger", "Telegram"),
            InstalledApp("org.mozilla.firefox", "Firefox"),
            InstalledApp("com.example.reader", "Reader"),
            InstalledApp("com.example.notes", "Notes"),
            InstalledApp("com.example.player", "Player"),
            InstalledApp("com.example.camera", "Camera"),
            InstalledApp("com.example.mail", "Mail"),
        ).sortedBy { it.label.lowercase() }

        /** By the uids of the connection fixtures (`honk/connections`); any other uid is unknown, as a shared one is. */
        val SAMPLE_OWNERS = mapOf(
            10042L to InstalledApp("com.android.chrome", "Chrome"),
            10051L to InstalledApp("com.google.android.youtube", "YouTube"),
            10063L to InstalledApp("org.telegram.messenger", "Telegram"),
        )
    }
}
