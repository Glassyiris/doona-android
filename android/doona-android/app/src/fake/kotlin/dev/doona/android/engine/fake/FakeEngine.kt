package dev.doona.android.engine.fake

import dev.doona.android.engine.Engine
import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.NetworkState
import dev.doona.android.engine.NetworkTransport
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Settings
import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic
import kotlinx.coroutines.flow.MutableStateFlow

/** In-memory Android host state. The pages' native HTTP fixtures supply their management data. */
class FakeEngine(status: Status = Status.Stopped, traffic: Traffic = Traffic()) : Engine {
    override val ready = MutableStateFlow(true)
    override val status = MutableStateFlow(status)
    override val traffic = MutableStateFlow(traffic)
    override val settings = MutableStateFlow(Settings())
    override val perAppLoaded = MutableStateFlow(true)
    override val warning = MutableStateFlow<ErrorCode?>(null)
    override val network = MutableStateFlow(NetworkState(NetworkTransport.WiFi, metered = false, validated = true))

    override fun connect() {
        if (status.value !is Status.Running) status.value = Status.Running(0)
    }
    override fun disconnect() {
        status.value = Status.Stopped
    }
    override suspend fun setPerApp(perApp: PerApp): Result<Unit> {
        settings.value = Settings(perApp)
        perAppLoaded.value = true
        return Result.success(Unit)
    }
}
