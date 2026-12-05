package dev.doona.android.app

import android.content.ComponentName
import androidx.activity.ComponentActivity
import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.PolicyHonkFixtures
import org.robolectric.Shadows.shadowOf

/**
 * The JVM has no native core, so honk's native API answers with the RV sample ([PolicyHonkFixtures.rvSample]), adding
 * Harbor Cloud for any add.
 */
open class DoonaTestApplication : DoonaApplication() {
    override fun onCreate() {
        super.onCreate()
        // AGP application host tests reuse the tested APK's binary resource manifest. Robolectric
        // therefore misses this entry from ui-test-manifest in testReleaseImplementation. Register
        // the real Compose test Activity only in the test package manager, never in the release APK.
        val packages = shadowOf(packageManager)
        val activity = packages.addActivityIfNotPresent(ComponentName(this, ComponentActivity::class.java))
        activity.exported = true
        activity.theme = android.R.style.Theme_Material_Light_NoActionBar
        packages.addOrUpdateActivity(activity)
    }

    override fun createNativeApi(): NativeApi = PolicyHonkFixtures.rvSample().apply {
        on("POST", "/api/v1/providers", 201, HonkFixtures.body("providers/created-harbor"))
    }
}
