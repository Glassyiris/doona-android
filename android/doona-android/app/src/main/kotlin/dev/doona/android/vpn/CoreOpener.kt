package dev.doona.android.vpn

import dev.doona.android.data.network.UnderlyingNetwork
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeResponse
import dev.doona.android.honk.nativeJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

internal sealed interface CoreOpenState {
    data object Live : CoreOpenState
    data class Recovery(val code: String) : CoreOpenState
    data class Failed(val structuredErrorJson: String, val incompatible: Boolean = false) : CoreOpenState
}

internal class CoreOpener(
    private val core: EmbeddedCore,
    private val dataDir: () -> File,
    private val io: CoroutineDispatcher,
    private val seed: suspend (File) -> Unit,
    private val network: () -> UnderlyingNetwork,
    private val performanceMode: suspend () -> Boolean,
) {
    private val mutex = Mutex()
    private val result = MutableStateFlow<CoreOpenState?>(null)
    val state = result.asStateFlow()

    private val incompatible = CoreOpenState.Failed(INTERNAL_FAILURE, incompatible = true)

    fun disable() {
        result.value = incompatible
    }

    private fun cached() = result.value?.takeUnless { it is CoreOpenState.Failed && !it.incompatible }

    suspend fun ensureOpen(): CoreOpenState = cached() ?: mutex.withLock {
        cached() ?: open().also { result.value = it }
    }

    private suspend fun open(): CoreOpenState = try {
        withContext(io) {
            val dir = dataDir().canonicalFile
            check(dir.isDirectory || dir.mkdirs()) { "Cannot create core data directory" }
            seed(dir)
            val config = InitialConfig.prepare(dir)
            val workers = if (storedPerformanceMode()) 4 else 2
            val json = nativeJson.parseToJsonElement(core.open(dir.path, config.path, workers, network().dnsJson)).jsonObject
            when (json.getValue("mode").jsonPrimitive.content) {
                "live" -> CoreOpenState.Live
                "recovery" -> CoreOpenState.Recovery(json.getValue("error").jsonObject.getValue("code").jsonPrimitive.content)
                else -> CoreOpenState.Failed(INTERNAL_FAILURE)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: LinkageError) {
        incompatible
    } catch (e: Exception) {
        CoreOpenState.Failed(safeStartError(e.message))
    }

    private suspend fun storedPerformanceMode(): Boolean = try {
        performanceMode()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    fun recovered() {
        val previous = result.value
        if (previous is CoreOpenState.Recovery) result.compareAndSet(previous, CoreOpenState.Live)
    }
}

internal class OpenedNativeApi(private val opener: CoreOpener, private val core: EmbeddedCore) : NativeApi {
    override fun call(method: String, path: String, body: String?, headers: Map<String, String>): NativeResponse {
        val state = runBlocking { opener.ensureOpen() }
        if (state is CoreOpenState.Failed) throw IllegalStateException(state.structuredErrorJson)
        val response = try {
            core.call(method, path, body, headers)
        } catch (e: LinkageError) {
            opener.disable()
            throw IllegalStateException(INTERNAL_FAILURE, e)
        }
        // The embedded recovery router installs the live plane before acknowledging activation.
        if (state is CoreOpenState.Recovery && method == "POST" && activation.matches(path) && response.status in 200..299) opener.recovered()
        return response
    }

    private val activation = Regex("/api/v1/x-honk/config/revisions/[0-9]+/activate")
}
