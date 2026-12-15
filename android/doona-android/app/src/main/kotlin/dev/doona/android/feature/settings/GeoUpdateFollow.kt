package dev.doona.android.feature.settings

import dev.doona.android.feature.model.RvGeoData
import dev.doona.android.honk.NativeSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/**
 * Asks honk to update the GeoIP/GeoSite data (with [ask]), or follows the update it already runs (one started elsewhere or by the
 * schedule), and waits for its end, at most [followFor], reading every [poll]. The row on 設定 and the page of the data
 * follow an update through this one function. With no [ask] it only follows: it reads and never sends the request that
 * starts a download, which a page that merely opened must not do. Null when the update did not end in time or could not
 * be followed; [onCancelled] runs before the cancellation goes on, so the caller can drop the state it set for the wait.
 */
internal suspend fun NativeSettings.followGeoUpdate(io: CoroutineDispatcher, poll: Duration, followFor: Duration, ask: Boolean = true, onCancelled: () -> Unit): RvGeoData? = try {
    withTimeoutOrNull(followFor) { withContext(io) { if (ask) updateGeo(poll) else watchGeo(poll) } }
} catch (cancelled: CancellationException) {
    onCancelled()
    throw cancelled
} catch (_: Exception) {
    null
}
