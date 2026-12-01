package dev.doona.android.feature.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.errorCode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What a diagnostic page has read: [value], the value it shows, and [failure], why the last read failed (null: it did
 * not); neither until honk first answers. A read again that failed for a passing reason keeps [value] with its
 * [failure] ([diagAnswer]); any other failure leaves no value. [busy] while 載入較舊記錄 asks for more, and
 * [moreFailure] when it failed.
 */
internal data class DiagReadState<T>(
    val value: T? = null,
    val failure: ErrorCode? = null,
    val answered: Boolean = false,
    val busy: Boolean = false,
    val moreFailure: ErrorCode? = null,
)

/**
 * A diagnostic page's read, held by its entry, so a page pushed as a step of it (流量路徑, a DNS record) shows what the
 * page read and the page shows it again when the step is popped, without reading again. It reads when it is made, on
 * [reload], and when a page showing it comes back after none did ([shown]: back from another page), on [reads]; a
 * reload keeps the last answer until honk answers again.
 */
internal class DiagReadModel<T>(private val read: () -> T, private val reads: CoroutineDispatcher = Dispatchers.IO) : ViewModel() {
    private val state = MutableStateFlow(DiagReadState<T>())
    val uiState: StateFlow<DiagReadState<T>> = state.asStateFlow()
    private var job: Job? = null

    /** How many pages now show this read (a page and its step, while one comes and the other goes), and whether one has. */
    private var showing = 0
    private var shownOnce = false

    init {
        reload()
    }

    /**
     * A page showing this read came into composition or back into sight: back from another page, which covered it, it reads again; back
     * from its own step, which showed it until this page came back, it does not.
     */
    fun shown() {
        if (showing++ == 0 && shownOnce) reload()
        shownOnce = true
    }

    /** A page showing this read left the composition. */
    fun hidden() {
        showing--
    }

    fun reload() {
        job?.cancel()
        job = viewModelScope.launch {
            val answer = withContext(reads) { runCatching(read) }
            state.update { s ->
                val (shown, code) = diagAnswer(s.value?.let { Result.success<T>(it) to s.failure }, answer)
                DiagReadState(shown.getOrNull(), code ?: shown.exceptionOrNull()?.errorCode(), answered = true)
            }
        }
    }

    /** Reads [next] and adds it to the value with [add], once at a time; a read again or a failure keeps what was read. */
    fun <R> more(next: () -> R, add: (T, R) -> T) {
        if (state.value.busy) return
        state.update { it.copy(busy = true) }
        val reading = job
        viewModelScope.launch {
            val answer = withContext(reads) { runCatching(next) }
            // A read again since this started replaced what this would add to.
            if (job !== reading) return@launch
            state.update { s ->
                val value = s.value
                if (value == null) s.copy(busy = false) else answer.fold({ s.copy(value = add(value, it), busy = false, moreFailure = null) }, { s.copy(busy = false, moreFailure = it.errorCode()) })
            }
        }
    }

    companion object {
        fun <T> factory(read: () -> T): ViewModelProvider.Factory = viewModelFactory { initializer { DiagReadModel(read) } }
    }
}
