package dev.doona.android.vpn

import dev.doona.android.engine.Status
import dev.doona.android.honk.NativeRevisions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** Only an opened, manageable core can have a repair revision. Never retry a failed first import just to show a notice. */
internal class ConfigRestore(private val state: () -> CoreOpenState?, private val revisions: NativeRevisions, private val io: CoroutineDispatcher) {
    private val restoring = Mutex()

    private fun opened() = when (state()) {
        CoreOpenState.Live, is CoreOpenState.Recovery -> true
        else -> false
    }

    suspend fun canOffer(): Boolean = opened() && query { revisions.revisions().previous != null }

    suspend fun restore(generation: Long, session: () -> Session, onRestored: (Long) -> Unit) {
        if (!restoring.tryLock()) return
        try {
            val restored = query {
                val current = session()
                current.generation == generation && current.status is Status.Failed && opened() &&
                    current.startErrorJson?.let { StartProblem.from(it).configuration } == true && revisions.restorePrevious()
            }
            if (restored && session().generation == generation) onRestored(generation)
        } finally {
            restoring.unlock()
        }
    }

    private suspend fun query(read: suspend () -> Boolean): Boolean = try {
        withContext(io) { read() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    } catch (_: LinkageError) {
        false
    }
}
