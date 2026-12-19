package dev.doona.android.vpn

import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeResponse
import dev.doona.android.honk.NativeStream
import kotlinx.coroutines.runBlocking

/** Blocking like NativeApi: no management call races the initial import or retries an incompatible library. */
internal class OpenedNativeApi(private val opener: CoreOpener, private val load: () -> NativeApi) : NativeApi {
    override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse = opened { it.call(method, path, body, headers) }

    override fun stream(path: String, lastEventId: String?): NativeStream = opened { it.stream(path, lastEventId) }

    override fun daeHttpOrigins(text: String): List<String> = opened { it.daeHttpOrigins(text) }

    override suspend fun reloaded() = opener.reloaded()

    private inline fun <T> opened(use: (NativeApi) -> T): T {
        val state = opener.state.value?.takeIf { it == CoreState.Ready || it == CoreState.Recovery } ?: runBlocking { opener.open() }
        check(state !is CoreState.Failed) { "Core unavailable" }
        return try {
            use(load())
        } catch (e: LinkageError) {
            opener.disable()
            throw IllegalStateException("Incompatible core", e)
        }
    }
}
