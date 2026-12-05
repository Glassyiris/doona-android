package dev.doona.android.app

import dev.doona.android.honk.HonkFixtures
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.PolicyHonkFixtures

/**
 * The JVM has no native core, so honk's native API answers with the RV sample ([PolicyHonkFixtures.rvSample]), adding
 * Harbor Cloud for any add and taking the rewrite of its entry.
 */
open class DoonaTestApplication : DoonaApplication() {
    override fun createNativeApi(): NativeApi = PolicyHonkFixtures.rvSample().apply {
        on("POST", "/api/v1/providers", 201, HonkFixtures.body("providers/created-harbor"))
        // Harbor Cloud's entry is set to fetch it directly before its first fetch.
        on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
    }
}
