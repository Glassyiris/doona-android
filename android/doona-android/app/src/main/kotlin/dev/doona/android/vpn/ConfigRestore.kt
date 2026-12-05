package dev.doona.android.vpn

import dev.doona.android.engine.Status
import dev.doona.android.honk.NativeRevisions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

internal data class RestoreTarget(val expectedActive: Long, val targetRevision: Long)

/** Only an opened, manageable core can have a repair revision. Never retry a failed first import just to show a notice. */
internal class ConfigRestore(private val state: () -> CoreOpenState?, private val revisions: NativeRevisions, private val io: CoroutineDispatcher) {
    private val restoring = Mutex()

    private fun opened() = when (state()) {
        CoreOpenState.Live, is CoreOpenState.Recovery -> true
        else -> false
    }

    suspend fun offer(failedRevision: Long?): RestoreTarget? = if (!opened()) {
        null
    } else {
        query {
            val history = revisions.revisions()
            val active = history.active ?: return@query null
            if (failedRevision != null && failedRevision != active) null else history.previous?.let { RestoreTarget(active, it.revision) }
        }
    }

    suspend fun restore(generation: Long, target: RestoreTarget, session: () -> Session, onRestored: (Long) -> Unit) {
        if (!restoring.tryLock()) return
        try {
            val restored = query {
                if (!opened() || !session().canRestore(generation)) return@query false
                val history = revisions.revisions()
                if (history.active != target.expectedActive || history.revisions.none { it.revision == target.targetRevision }) return@query false
                if (!session().canRestore(generation)) return@query false
                revisions.activate(target.targetRevision)
                true
            }
            if (restored == true && session().canRestore(generation)) onRestored(generation)
        } finally {
            restoring.unlock()
        }
    }

    private fun Session.canRestore(expected: Long) = generation == expected && status is Status.Failed && startErrorJson?.let { StartProblem.from(it).configuration } == true

    private suspend fun <T> query(read: suspend () -> T): T? = try {
        withContext(io) { read() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    } catch (_: LinkageError) {
        null
    }
}
