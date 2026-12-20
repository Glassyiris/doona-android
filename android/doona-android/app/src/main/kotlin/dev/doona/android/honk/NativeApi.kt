package dev.doona.android.honk

/**
 * honk's native HTTP API served in-process: [path] is the request target with its query, such as
 * `/api/v1/providers?cursor=c1`, [body] is a JSON document or null for none, and [headers] go with the request as given,
 * such as `If-Match`; without a `Content-Type` the core sends `application/json`. Blocking; call it on `Dispatchers.IO`.
 */
interface NativeApi {
    fun call(method: String, path: String, body: String?, headers: Map<String, String> = emptyMap()): NativeResponse

    /**
     * Opens honk's SSE stream at [path] (`/api/v1/events` or `/api/v1/logs`, with its query), after [lastEventId] when
     * given. Blocking, as [call] is; read it with [events]. An API without streams refuses to open one.
     */
    fun stream(path: String, lastEventId: String?): NativeStream = throw UnsupportedOperationException("no streams")

    /** The origins of the plain-HTTP subscriptions in a dae config [text], as honk parses it. */
    fun daeHttpOrigins(text: String): List<String> = throw UnsupportedOperationException("no config parser")
}

/**
 * One open SSE stream. [next] blocks until its next item, in order; [close], from any thread, ends it and wakes a
 * waiting [next] with the end. After [close], [next] is the end at once.
 */
interface NativeStream : AutoCloseable {
    /** The next [NativeEvent]; the [NativeResponse] honk refused the stream with, the last item; or null at the end. */
    fun next(): NativeStreamItem?

    override fun close()
}

/** What [NativeStream.next] gives. */
sealed interface NativeStreamItem

/** The HTTP status, body and Retry-After polling floor in seconds (zero when absent). */
data class NativeResponse(val status: Int, val body: String, val retryAfterSeconds: Long = 0) : NativeStreamItem

/** One SSE event: its id, the cursor to resume after, its name and its data. */
data class NativeEvent(val id: String?, val event: String, val data: String) : NativeStreamItem
