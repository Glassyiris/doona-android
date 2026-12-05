package dev.doona.android.app

import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.PolicyHonkFixtures

/**
 * The JVM has no native core, so honk's native API answers with the RV sample ([PolicyHonkFixtures.rvSample]), adding
 * Harbor Cloud for any add.
 */
open class DoonaTestApplication : DoonaApplication() {
    override fun createNativeApi(): NativeApi = PolicyHonkFixtures.rvSample().apply {
        on("POST", "/api/v1/providers", 201, HonkFixtures.body("providers/created-harbor"))
    }
}
