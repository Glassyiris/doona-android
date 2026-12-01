package dev.doona.android.prototype.rv.subs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.doona.android.feature.localnetwork.LocalNetworkPrompt
import dev.doona.android.feature.model.RvSubscription
import dev.doona.android.feature.nodes.ui.LocalRvRowActions
import dev.doona.android.feature.subscriptions.CHAIN_HOPS
import dev.doona.android.feature.subscriptions.RvAddFailure
import dev.doona.android.feature.subscriptions.RvAddNodeSheet
import dev.doona.android.feature.subscriptions.RvAddPhase
import dev.doona.android.feature.subscriptions.RvAddState
import dev.doona.android.feature.subscriptions.RvInlineActions
import dev.doona.android.feature.subscriptions.RvSubDetailState
import dev.doona.android.feature.subscriptions.RvSubsActions
import dev.doona.android.feature.subscriptions.RvSubsPage
import dev.doona.android.feature.subscriptions.addNodeCheck
import dev.doona.android.feature.subscriptions.addNodeLines
import dev.doona.android.feature.subscriptions.addNodeUnread
import dev.doona.android.feature.subscriptions.rvAgentOf
import dev.doona.android.prototype.rv.RV_TEST_MS
import dev.doona.android.prototype.rv.RvSampleRun
import dev.doona.android.prototype.rv.data.RvData
import dev.doona.android.prototype.rv.gallery.RV_SAMPLE_LINK
import kotlinx.coroutines.delay

/** The routes of the subscription pages in the preview activity; a route's argument follows its name after a colon. */
internal object RvSubsRoutes {
    const val LIST = "subs"
    const val DETAIL = "sub"
    const val ADD = "sub-add"

    /** 活動 under the deep link's question, as `clash://install-config` would open it. */
    const val IMPORT = "sub-import"

    /** [LIST]'s argument that opens 新增節點's sheet on it, as the app's 新增節點 does from 節點. */
    const val ADD_NODE = "add-node"
    val all = setOf(LIST, DETAIL, ADD)
}

/**
 * The subscription pages with invented behaviour: 訂閱 (`subs`, whose 更新 and 全部更新 run [RvSampleRun.update];
 * `subs:failed` with Harbor Cloud's failed update, or `subs:add-node` with 新增節點's sheet open), a subscription
 * (`sub:<id>`), and 新增訂閱 (`sub-add`, or `sub-add:<phase>`: `importing`, `done`, `unreachable`,
 * `not-subscription`, `too-large`, `lan-ask` or `lan-denied` with a link on the local network, and `user-agent` or
 * `user-agent-invalid` with a User-Agent typed). An import runs for [IMPORT_MS] and then lists Harbor Cloud's nodes.
 */
@Composable
internal fun RvSubsRoute(route: String, run: RvSampleRun, push: (String) -> Unit, pop: () -> Unit) {
    val arg = route.substringAfter(':', "")
    when (route.substringBefore(':')) {
        RvSubsRoutes.LIST -> {
            var state by remember { mutableStateOf(rvSubsStateSample(failed = if (arg == FAILED) rvFetchFailedSample(RvData.subscriptions.first().id) else null)) }
            val delete = requireNotNull(LocalRvRowActions.current.deleteSubscription)
            val actions = RvSubsActions(
                back = pop,
                open = { push("${RvSubsRoutes.DETAIL}:$it") },
                add = { push(RvSubsRoutes.ADD) },
                update = {
                    state = state.copy(failed = null)
                    run.update(it)
                },
                updateAll = {
                    state = state.copy(failed = null)
                    run.updateAll()
                },
                delete = { state = state.copy(deletingId = it) },
                confirmDelete = { id ->
                    delete(id)
                    state = state.copy(deletingId = null)
                },
            )
            var sheet by remember { mutableStateOf(if (arg == RvSubsRoutes.ADD_NODE) RvAddNodeSheet(clipboard = true) else null) }
            LaunchedEffect(sheet?.adding) {
                if (sheet?.adding != true) return@LaunchedEffect
                delay(RV_TEST_MS)
                sheet = null
            }
            val inline = addNodeActions(run.nodes.map { it.name }.toSet(), { sheet }) { sheet = it }
            RvSubsPage(state.copy(subscriptions = run.subscriptions), actions, addNode = inline.add)
            RvAddNodeSheet(sheet, inline, hopNodes = run.nodes)
        }

        RvSubsRoutes.DETAIL -> {
            val sub = run.subscriptions.first { it.id == arg }
            var state by remember { mutableStateOf(RvSubDetailState()) }
            RvSubDetailSample(sub, state, { state = it }, onBack = pop, onUpdate = { run.update(sub.id) }, onUserAgent = { agent ->
                run.subscriptions = run.subscriptions.map { if (it.id == arg) it.copy(userAgent = agent) else it }
            })
        }

        else -> {
            var state by remember { mutableStateOf(rvAddSample(arg)) }
            var lan by remember { mutableStateOf(rvAddSampleLan(arg)) }
            LaunchedEffect(state.phase) {
                if (state.phase is RvAddPhase.Importing) {
                    delay(IMPORT_MS)
                    val sample = RvData.subscriptions.first()
                    val sub = sample.copy(name = state.name.ifBlank { sample.name }, userAgent = rvAgentOf(state.userAgent))
                    if (run.subscriptions.none { it.id == sub.id }) {
                        run.subscriptions += sub
                        run.nodes += RvData.nodes.filter { it.subscriptionId == sub.id }.map { it.copy(subscription = sub.name) }
                        if (run.nodes.none { it.id == run.currentId }) run.currentId = run.nodes.first().id
                    }
                    state = state.copy(phase = RvAddPhase.Done(sub))
                }
            }
            RvSubAddSample(
                state,
                { state = it },
                onPaste = { state = state.copy(link = RV_SAMPLE_LINK) },
                onImport = { state = state.copy(phase = RvAddPhase.Importing(IMPORTED_BYTES, IMPORTED_SHARE)) },
                onBack = pop,
                lan = lan,
                // 繼續 stands for Android's dialog answered yes, and the import runs; 開啟設定 leaves the page as it was.
                onLanConfirm = {
                    if (lan == LocalNetworkPrompt.Ask) state = state.copy(phase = RvAddPhase.Importing(IMPORTED_BYTES, IMPORTED_SHARE))
                    lan = null
                },
                onLanDismiss = { lan = null },
            )
        }
    }
}

/**
 * 新增節點's sheet answered as the app's AddNodeViewModel answers it, on the sample's node [names]: the clipboard's row
 * pastes a 東京 03 link, the field says what it holds, and 新增 adds for [RV_TEST_MS], the sheet taking no change, then
 * closes it as an add that went through.
 */
private fun addNodeActions(names: Set<String>, sheet: () -> RvAddNodeSheet?, set: (RvAddNodeSheet?) -> Unit): RvInlineActions {
    fun change(change: (RvAddNodeSheet) -> RvAddNodeSheet) {
        sheet()?.takeIf { !it.adding }?.let { set(change(it)) }
    }

    fun write(text: String) = change { it.copy(text = text, clipboard = false, check = addNodeCheck(addNodeLines(text), names, addNodeUnread(text))) }
    return RvInlineActions(
        add = { set(RvAddNodeSheet(clipboard = true)) },
        close = { set(null) },
        edit = ::write,
        paste = { write(NODE_LINK) },
        confirmAdd = { change { it.copy(adding = true) } },
        tab = { chain -> change { it.copy(chain = chain) } },
        nameChain = { name -> change { it.copy(name = name, nameTaken = name.trim() in names) } },
        hop = { id -> change { it.copy(hops = if (id in it.hops) it.hops - id else (it.hops + id).takeIf { hops -> hops.size <= CHAIN_HOPS.last } ?: it.hops) } },
    )
}

/** The subscription as the sample's update leaves it: fetched now, its provider counting [REFRESH_USED] more used. */
internal fun RvSubscription.refreshed() = copy(updatedAtEpochMs = RvData.nowEpochMs, usedBytes = usedBytes?.plus(REFRESH_USED.toBigInteger()))

/** The add page in one of its phases, with the sample link typed for every phase after editing. */
internal fun rvAddSample(phase: String): RvAddState {
    val typed = RvAddState(link = RV_SAMPLE_LINK, name = RvData.subscriptions.first().name)
    return when (phase) {
        "importing" -> typed.copy(phase = RvAddPhase.Importing(IMPORTED_BYTES, IMPORTED_SHARE))
        "importing-unknown" -> typed.copy(phase = RvAddPhase.Importing(null, null))
        "done" -> typed.copy(phase = RvAddPhase.Done(RvData.subscriptions.first()))
        "unreachable" -> typed.copy(phase = RvAddPhase.Failed(RvAddFailure.Unreachable))
        "not-subscription" -> typed.copy(phase = RvAddPhase.Failed(RvAddFailure.NotSubscription))
        "too-large" -> typed.copy(phase = RvAddPhase.Failed(RvAddFailure.TooLarge))
        "lan-ask", "lan-denied" -> typed.copy(link = RV_LAN_LINK, name = "")
        "user-agent" -> typed.copy(userAgent = RV_SAMPLE_AGENT)
        "user-agent-invalid" -> typed.copy(userAgent = RV_SAMPLE_AGENT + RV_SAMPLE_AGENT_BAD)
        else -> RvAddState()
    }
}

/** The local network prompt over the add page in [phase]: the ask or the refusal for a link on the local network. */
internal fun rvAddSampleLan(phase: String): LocalNetworkPrompt? = when (phase) {
    "lan-ask" -> LocalNetworkPrompt.Ask
    "lan-denied" -> LocalNetworkPrompt.Denied
    else -> null
}

private const val FAILED = "failed"

/** A User-Agent as a client sends it, and a tail the core refuses (not printable ASCII). */
internal const val RV_SAMPLE_AGENT = "clash.meta/1.19.0"
internal const val RV_SAMPLE_AGENT_BAD = " 測試"

/** A subscription served on the local network, which needs the local network permission. */
internal const val RV_LAN_LINK = "http://192.168.1.20/sub.yaml"
private const val IMPORT_MS = 1_500L

/** What a subscription used between its last fetch and the sample's update: 180 MB. */
private const val REFRESH_USED = 180_000_000L
private const val NODE_LINK = "vless://b831381d-6324-4d53-ad4f-8cda48b30811@203.0.113.24:443?security=reality&type=tcp#%E6%9D%B1%E4%BA%AC%2003"

/** Halfway through Harbor Cloud's body: 1.24 MB of about 3.1 MB. */
private const val IMPORTED_BYTES = 1_240_000L
private const val IMPORTED_SHARE = 0.4f
