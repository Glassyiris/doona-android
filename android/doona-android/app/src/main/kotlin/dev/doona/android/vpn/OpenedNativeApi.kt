package dev.doona.android.vpn

import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeResponse
import kotlinx.coroutines.runBlocking

/** Blocking like NativeApi: no management call races the initial import or retries an incompatible library. */
internal class OpenedNativeApi(private val opener: CoreOpener, private val load: () -> NativeApi) : NativeApi {
    override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse {
        val state = runBlocking { opener.open() }
        check(state !is CoreState.Failed) { "Core unavailable" }
        return try {
            load().call(method, path, body, headers)
        } catch (e: LinkageError) {
            opener.disable()
            throw IllegalStateException("Incompatible core", e)
        }
    }
}
