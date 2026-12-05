package dev.doona.android.engine.fake

import dev.doona.android.engine.Engine
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.NetworkTransport
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Settings
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Deterministic in-memory [Engine] for previews and screenshot tests; it never touches honk or a tunnel. The pages read
 * honk through a fake native API instead. A test sets the flows directly.
 */
class FakeEngine(status: Status = Status.Stopped, traffic: Traffic? = null) : Engine {
    override val ready = MutableStateFlow(true)
    override val status = MutableStateFlow(status)
    override val traffic = MutableStateFlow(traffic)
    override val settings: StateFlow<Settings> get() = settingsFlow
    private val settingsFlow = MutableStateFlow(Settings())

    /** True: the fake's policy is there from the start; a test sets false to stand for a stored policy still being read. */
    override val perAppLoaded = MutableStateFlow(true)

    /** Unmetered Wi-Fi that Android validated. A test sets another state, such as offline. */
    override val network = MutableStateFlow(NetworkState(NetworkTransport.WiFi, metered = false, validated = true))

    override fun connect() {
        if (status.value is Status.Running) return
        status.value = Status.Running(sinceEpochMs = 0)
    }

    override fun disconnect() {
        status.value = Status.Stopped
    }

    override suspend fun setPerApp(perApp: PerApp): Result<Unit> {
        settingsFlow.update { it.copy(perApp = perApp) }
        return Result.success(Unit)
    }

    companion object {
        /** Download near 3.9 MB/s and upload near 330 KB/s. */
        val SAMPLE_TRAFFIC = Traffic(upRate = 330_000, downRate = 3_900_000)
    }
}
