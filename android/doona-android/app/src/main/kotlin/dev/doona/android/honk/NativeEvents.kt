package dev.doona.android.honk

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/** Where a stream resumes: the id of the last event handled, kept across collections of [events]. */
internal class StreamCursor {
    @Volatile
    var id: String? = null
        private set

    fun handled(event: NativeEvent?) {
        if (event == null) id = null else event.id?.let { id = it }
    }
}

/**
 * Collecting opens honk's SSE stream at [path] in [context]; cancelling closes it. The collector records or skips
 * each event, then commits it with [StreamCursor.handled]. The next read waits until the collector returns.
 * When honk ends the stream, it opens again after [retryMs]. An expired cursor emits null (a gap); the collector
 * clears the cursor by handling the gap. Any other refusal ends the flow with honk's error.
 */
internal fun NativeApi.events(path: String, cursor: StreamCursor, context: CoroutineContext = Dispatchers.IO, retryMs: Long = STREAM_RETRY_MS): Flow<NativeEvent?> = flow {
    val handled = Channel<Unit>()
    channelFlow {
        suspend fun deliver(event: NativeEvent?) {
            send(event)
            handled.receive()
        }
        var backoffMs = retryMs
        while (true) {
            var received = false
            val refusal = read(path, cursor) { event ->
                received = true
                deliver(event)
            }
            if (refusal != null && cursorExpired(refusal)) {
                backoffMs = retryMs
                deliver(null)
            } else {
                refusal?.expectOk("GET", path)
                if (received) backoffMs = retryMs
                delay(backoffMs)
                if (backoffMs > 0L) backoffMs = (backoffMs * 2).coerceAtMost(MAX_STREAM_RETRY_MS)
            }
        }
    }.buffer(Channel.RENDEZVOUS).flowOn(context).collect {
        emit(it)
        handled.send(Unit)
    }
}

/**
 * One connection of the stream at [path], each event to [onEvent] until it ends: honk's refusal, or null when honk or
 * its body ended it. The stream is closed when this returns or is cancelled; a cancel closes it from another
 * coroutine, as a blocked [NativeStream.next] sees no cancel. That coroutine starts at once, so a cancel before it
 * was dispatched still runs its close.
 */
private suspend fun NativeApi.read(path: String, cursor: StreamCursor, onEvent: suspend (NativeEvent) -> Unit): NativeResponse? {
    currentCoroutineContext().ensureActive()
    val stream = stream(path, cursor.id)
    val closed = AtomicBoolean(false)
    val closeOnce = { if (closed.compareAndSet(false, true)) stream.close() }
    return try {
        coroutineScope {
            val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    closeOnce()
                }
            }
            try {
                var item = stream.next()
                while (item is NativeEvent) {
                    onEvent(item)
                    item = stream.next()
                }
                item as NativeResponse?
            } finally {
                closer.cancel()
            }
        }
    } finally {
        closeOnce()
    }
}

private fun cursorExpired(refusal: NativeResponse): Boolean {
    if (refusal.status != 409) return false
    val code = runCatching { nativeJson.parseToJsonElement(refusal.body).jsonObject["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content }
    return code.getOrNull() == "event_cursor_expired"
}

/** The initial pause before a stream honk ended opens again, backed off up to [MAX_STREAM_RETRY_MS]. */
private const val STREAM_RETRY_MS = 1_000L
private const val MAX_STREAM_RETRY_MS = 30_000L
