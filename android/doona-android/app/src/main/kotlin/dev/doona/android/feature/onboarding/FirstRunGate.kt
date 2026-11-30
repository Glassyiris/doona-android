package dev.doona.android.feature.onboarding

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.app.nativeApi
import dev.doona.android.designsystem.rv.RvFadeThrough
import dev.doona.android.engine.Engine
import dev.doona.android.engine.Status
import dev.doona.android.feature.subscriptions.ImportState
import dev.doona.android.feature.subscriptions.SubscriptionImports
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.ProviderKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/**
 * Whether the 活動 tab shows the welcome page: only once the engine has loaded ([ready]), so the saved subscriptions are
 * not mistaken for none, while honk has no subscription and no node at all ([anyNode] false: nodes written into the
 * configuration keep 活動; null while not known yet), and no tunnel runs, so removing the last subscription never hides
 * a running tunnel's status or its switch. Before [ready] the tab shows 活動, which draws its own loading state.
 */
internal fun showsWelcome(ready: Boolean, subscriptions: Int, anyNode: Boolean?, status: Status): Boolean =
    ready && subscriptions == 0 && anyNode == false && (status is Status.Stopped || status is Status.Failed)

/**
 * The first run's state holder (plan §2.2): honk's subscriptions and nodes, as the subscription and node pages read them.
 * honk pushes nothing, so it is asked once the engine is ready, again once one of [imports] adds a subscription, and on
 * each new collection: a subscription is deleted only on another page, so coming back to 活動 reads honk again.
 */
internal class FirstRunViewModel(
    engine: Engine,
    api: NativeApi,
    imports: StateFlow<ImportState>,
    io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    /**
     * honk's subscription count and whether it holds a node, read on [io]; its nodes are asked only while no subscription
     * is there. Null before the engine is ready and after a failed read.
     */
    private val honk: Flow<Pair<Int, Boolean>?> = combine(engine.ready, imports.map { it.added }.distinctUntilChanged()) { ready, _ -> ready }.map { ready ->
        if (!ready) return@map null
        try {
            withContext(io) {
                val catalog = NativeCatalog(api)
                val subscriptions = catalog.providers().count { it.kind == ProviderKind.Subscription }
                subscriptions to (subscriptions > 0 || catalog.nodes().any { it.providerId != null })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    val welcome: StateFlow<Boolean> =
        combine(engine.ready, honk, engine.status) { ready, honk, status ->
            showsWelcome(ready, honk?.first ?: 0, honk?.second, status)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), false)
}

/**
 * The 活動 tab's content: the welcome page ([RvWelcome]) on the first run, whose 新增訂閱 runs [onAdd], and [content],
 * 活動, otherwise (see [showsWelcome]); an add by [imports] hands over to 活動. [frame] holds the welcome page (the app's
 * tab frame with its nav, which folds and goes to the top with the page's scroll); [content] draws its own.
 */
@Composable
internal fun FirstRunGate(
    engine: Engine,
    imports: SubscriptionImports,
    onAdd: () -> Unit,
    frame: @Composable (ScrollState, @Composable () -> Unit) -> Unit,
    content: @Composable () -> Unit,
) {
    val api = nativeApi()
    val viewModel: FirstRunViewModel = viewModel(factory = viewModelFactory { initializer { FirstRunViewModel(engine, api, imports.state) } })
    FirstRunGate(viewModel, onAdd, frame, content)
}

/** The 活動 tab's content on a given [viewModel], as [FirstRunGate] draws it, for a caller (a test) that makes its own. */
@Composable
internal fun FirstRunGate(
    viewModel: FirstRunViewModel,
    onAdd: () -> Unit,
    frame: @Composable (ScrollState, @Composable () -> Unit) -> Unit,
    content: @Composable () -> Unit,
) {
    val welcome by viewModel.welcome.collectAsStateWithLifecycle()
    // The page changes in place, the old never seen with the new; each draws its own nav, so the one on its way out is
    // hidden from the screen reader, and the one coming in, drawn over it, takes every touch: one bar answers at a time.
    RvFadeThrough(welcome, "first run") { shown ->
        Box(if (shown == welcome) Modifier else Modifier.clearAndSetSemantics {}) {
            if (shown) {
                val scroll = rememberScrollState()
                frame(scroll) { RvWelcome(onAdd, scroll) }
            } else {
                content()
            }
        }
    }
}
