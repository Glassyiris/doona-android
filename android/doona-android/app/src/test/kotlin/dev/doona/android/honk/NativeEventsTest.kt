package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext

/** [events] over streams honk answers as scripted: each open takes the next script, and reads its items in order. */
class NativeEventsTest {
    private class Scripted(vararg scripts: List<NativeStreamItem?>) : NativeApi {
        private val scripts = ArrayDeque(scripts.toList())
        val opened = mutableListOf<String?>()
        var closed = 0

        override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse = error("unary")

        override fun stream(path: String, lastEventId: String?): NativeStream {
            opened += lastEventId
            val items = ArrayDeque(scripts.removeFirst())
            return object : NativeStream {
                override fun next() = items.removeFirstOrNull()

                override fun close() {
                    closed++
                }
            }
        }
    }

    /** A stream honk ended resumes after the last id; an expired cursor is one gap and a fresh start from the head. */
    @Test
    fun aDropResumesAndAnExpiredCursorIsAGap() = runBlocking {
        val api = Scripted(
            listOf(event("a"), event("b"), null),
            listOf(NativeResponse(409, refusal("event_cursor_expired"))),
            listOf(event("c")),
        )
        val cursor = StreamCursor()
        val read = api.events(PATH, cursor, EmptyCoroutineContext, retryMs = 0).onEach(cursor::handled).take(4).toList()
        assertEquals(listOf("a", "b", null, "c"), read.map { it?.id })
        assertEquals(listOf(null, "b", null), api.opened)
        assertEquals(3 to "c", api.closed to cursor.id)
    }

    @Test(timeout = 5_000)
    fun cancellationBeforeHandlingReplaysBothEventsAndGaps() = runBlocking {
        val expired = listOf(NativeResponse(409, refusal("event_cursor_expired")))
        val api = Scripted(listOf(event("a"), event("b")), listOf(event("b")), expired, expired, listOf(event("c")))
        val cursor = StreamCursor()
        val stream = api.events(PATH, cursor, Dispatchers.IO, retryMs = 0)
        stream.take(2).collect { if (it?.id == "a") cursor.handled(it) }
        assertEquals("b", stream.onEach(cursor::handled).first()?.id)
        assertEquals(null, stream.first())
        assertEquals(listOf(null, "c"), stream.onEach(cursor::handled).take(2).toList().map { it?.id })
        assertEquals(listOf(null, "a", "b", "b", null), api.opened)
    }

    /** Any other refusal ends the flow with honk's error, the stream closed. */
    @Test
    fun aRefusalEndsTheFlow() = runBlocking {
        val api = Scripted(listOf(NativeResponse(404, refusal("capability_not_supported"))))
        val failure = runCatching { api.events(PATH, StreamCursor(), EmptyCoroutineContext).toList() }.exceptionOrNull()
        assertEquals(ErrorCode.Unsupported, (failure as EngineException).code)
        assertEquals(1, api.closed)
    }

    /** Cancelling the collection closes a stream whose read waits, which ends that read. */
    @Test(timeout = 5_000)
    fun aCancelClosesAWaitingRead() = runBlocking {
        val closed = CountDownLatch(1)
        val waiting = CompletableDeferred<Unit>()
        val api = object : NativeApi {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse = error("unary")

            override fun stream(path: String, lastEventId: String?): NativeStream = object : NativeStream {
                var read = false

                override fun next(): NativeStreamItem? {
                    if (!read) return event("a").also { read = true }
                    waiting.complete(Unit)
                    closed.await()
                    return null
                }

                override fun close() = closed.countDown()
            }
        }
        val cursor = StreamCursor()
        val collecting = launch { api.events(PATH, cursor, Dispatchers.IO).collect(cursor::handled) }
        waiting.await()
        collecting.cancelAndJoin()
        assertEquals("a", cursor.id)
        assertTrue(closed.count == 0L)
    }

    @Test(timeout = 5_000)
    fun cancellationBeforeAndDuringStreamOpenNeverLeaksStream() = runBlocking {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        var cancelDuringOpen: Job? = null
        val api = object : NativeApi {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse = error("unary")

            override fun stream(path: String, lastEventId: String?): NativeStream {
                opened.incrementAndGet()
                cancelDuringOpen?.cancel()
                return object : NativeStream {
                    override fun next(): NativeStreamItem? = null

                    override fun close() {
                        closed.incrementAndGet()
                    }
                }
            }
        }
        val preCancelled = Job().apply { cancel() }
        CoroutineScope(coroutineContext + preCancelled).launch { api.events(PATH, StreamCursor(), EmptyCoroutineContext).collect {} }.join()
        assertEquals(0, opened.get())

        val during = launch { api.events(PATH, StreamCursor(), EmptyCoroutineContext).collect {} }
        cancelDuringOpen = during
        during.join()
        assertEquals(1, opened.get())
        assertEquals(1, closed.get())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun eofRetriesBackOffExponentiallyAndResetAfterEvent() = runTest {
        val times = mutableListOf<Long>()
        val scripts = ArrayDeque(listOf(emptyList<NativeStreamItem?>(), emptyList(), emptyList(), listOf(event("a"), null), emptyList()))
        val api = object : NativeApi {
            override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse = error("unary")

            override fun stream(path: String, lastEventId: String?): NativeStream {
                times += testScheduler.currentTime
                val items = ArrayDeque(scripts.removeFirstOrNull().orEmpty())
                return object : NativeStream {
                    override fun next() = items.removeFirstOrNull()

                    override fun close() = Unit
                }
            }
        }
        val io = StandardTestDispatcher(testScheduler)
        val job = launch { api.events(PATH, StreamCursor(), io, retryMs = 1_000L).collect {} }
        advanceTimeBy(8_500L)
        job.cancelAndJoin()
        // Empty EOFs back off 1s, 2s, 4s (at t=0, 1000, 3000, 7000); event at t=7000 resets delay to 1s (t=8000).
        assertEquals(listOf(0L, 1_000L, 3_000L, 7_000L, 8_000L), times)
    }

    private fun event(id: String) = NativeEvent(id, "log", "{}")

    private fun refusal(code: String) = """{"error":{"code":"$code","message":"m","details":null},"request_id":"request-1"}"""

    private companion object {
        const val PATH = "/api/v1/logs?level=info"
    }
}
