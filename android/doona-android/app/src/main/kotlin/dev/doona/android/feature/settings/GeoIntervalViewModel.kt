package dev.doona.android.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.model.RvGeoInterval
import dev.doona.android.feature.passing
import dev.doona.android.feature.rereads
import dev.doona.android.honk.NativeSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * GeoIP/GeoSite's 自動更新 over honk's schedule ([NativeSettings.geoInterval]): read when the page opens and after each
 * choice, which goes to honk. [state] is null until the first read ends; then honk's schedule, [RvGeoInterval.Unavailable]
 * when honk reports none, or a null [GeoIntervalState.selected] when honk did not answer (VPN off, q-k4-geooffline). A read
 * again that fails for a passing reason ([ErrorCode.passing]) keeps the schedule shown, with the read's failure.
 */
internal class GeoIntervalViewModel(private val honk: NativeSettings, private val io: CoroutineDispatcher = Dispatchers.IO) : ViewModel() {
    private val read = MutableStateFlow<GeoIntervalState?>(null)
    val state: StateFlow<GeoIntervalState?> = read.asStateFlow()

    init {
        load()
    }

    fun select(choice: RvGeoInterval) {
        viewModelScope.launch {
            try {
                withContext(io) { honk.setGeoInterval(choice) }
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A change honk did not confirm may have landed: the page shows what honk reads now, with the failure.
                if (e.errorCode().rereads) read()
                read.value = read.value?.copy(failure = choice to e.errorCode())
            }
        }
    }

    /** Reads honk's schedule again, the last failure dismissed. */
    fun load() {
        viewModelScope.launch { read() }
    }

    private suspend fun read() {
        val shown = read.value?.selected
        read.value = try {
            GeoIntervalState(withContext(io) { honk.geoInterval() } ?: RvGeoInterval.Unavailable)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val code = e.errorCode()
            if (shown != null && code.passing) GeoIntervalState(shown, readFailure = code) else GeoIntervalState(null)
        }
    }

    companion object {
        fun factory(honk: NativeSettings): ViewModelProvider.Factory = viewModelFactory {
            initializer { GeoIntervalViewModel(honk) }
        }
    }
}

/** 自動更新's page: honk's [selected] interval, null while honk does not answer; a choice's [failure], the last read's [readFailure]. */
internal data class GeoIntervalState(val selected: RvGeoInterval?, val failure: Pair<RvGeoInterval, ErrorCode>? = null, val readFailure: ErrorCode? = null)
