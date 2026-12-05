package dev.doona.android.app

import android.content.ComponentName
import androidx.activity.ComponentActivity
import org.robolectric.Shadows.shadowOf

/** AGP 9.5 merges ui-test-manifest into the release host manifest, but its binary resource APK uses the
 * shipping manifest. Expose the real Compose test host to Robolectric, not to the installed app. */
class ReleaseTestApplication : DoonaTestApplication() {
    override fun onCreate() {
        super.onCreate()
        val packages = shadowOf(packageManager)
        val host = packages.addActivityIfNotPresent(ComponentName(this, ComponentActivity::class.java))
        host.exported = true
        host.theme = android.R.style.Theme_Material_Light_NoActionBar
        packages.addOrUpdateActivity(host)
    }
}
