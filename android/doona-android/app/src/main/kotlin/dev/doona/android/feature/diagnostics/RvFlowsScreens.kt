package dev.doona.android.feature.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvAddRow
import dev.doona.android.designsystem.rv.RvAlpha
import dev.doona.android.designsystem.rv.RvAppDisc
import dev.doona.android.designsystem.rv.RvCaption
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvCardHeader
import dev.doona.android.designsystem.rv.RvFadeThrough
import dev.doona.android.designsystem.rv.RvFlag
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvPageHeader
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSegmented
import dev.doona.android.designsystem.rv.RvSize
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.designsystem.rv.RvStatusChip
import dev.doona.android.designsystem.rv.RvTag
import dev.doona.android.designsystem.rv.SEPARATOR
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.feature.model.text
import dev.doona.android.feature.nodes.rememberRowsComposed

/**
 * 流量記錄 (doona web's 分流 › 記錄): what honk recorded of the flows it routed, newest first. The caption counts the
 * retained flows; the two chips, faded until doona filters, stand for the web toolbar's 網路協定 and 狀態. 流量路徑 opens
 * the web's map tab as a page of its own. Each flow is its app (honk's uid), its target, the rule that decided and where
 * it went, its state over its transport and start; a tap opens the flow. Under the list, 觀測涵蓋範圍 says what honk can
 * see (the web's coverage badge spelt out), and 記錄設定 shows the recorder's mode (`recording.flows`); doona has no page
 * to change it yet.
 */
@Composable
internal fun RvFlowsScreen(
    flows: List<RvFlow>,
    map: RvFlowMap,
    coverage: List<RvCoverage>,
    recording: RvLabel?,
    onBack: () -> Unit,
    onMap: () -> Unit,
    onFlow: (RvFlow) -> Unit,
) {
    RvDiagPage(
        stringResource(R.string.rv_diag_flows),
        onBack,
        caption = pluralStringResource(R.plurals.rv_diag_flows_retained, flows.size, flows.size),
        control = { RvDiagChips(stringResource(R.string.rv_diag_all_protocols), stringResource(R.string.rv_diag_all_states)) },
    ) {
        RvGutter {
            RvCard {
                RvDiagNavRow(
                    R.drawable.rv_sym_call_split,
                    stringResource(R.string.rv_diag_traffic_path),
                    listOf(R.plurals.rv_diag_n_rules to map.rules.size, R.plurals.rv_diag_n_outbounds to map.outbounds.size, R.plurals.rv_diag_n_nodes to map.nodes.size)
                        .map { (id, n) -> pluralStringResource(id, n, n) }.joinToString(SEPARATOR),
                    onClick = onMap,
                )
            }
            // The rows that fill the window in the page's first frame, the rest one a frame after, as the node picker's.
            val composed = rememberRowsComposed(flows.size)
            RvCard { flows.take(composed()).forEach { FlowLine(it) { onFlow(it) } } }
        }
        RvDiagSection(stringResource(R.string.rv_diag_observation_coverage))
        RvGutter {
            RvCard { coverage.forEach { RvStatRow(it.scope.text(), it.value.text()) } }
            RvCard { RvDiagNavRow(R.drawable.rv_sym_settings, stringResource(R.string.rv_diag_recording_settings), recording?.text() ?: RV_NO_VALUE, onClick = null) }
        }
    }
}

/** One flow: the app, target:port cut in the middle, the rule and its outbound, the state over transport and start. */
@Composable
private fun FlowLine(flow: RvFlow, onClick: () -> Unit) {
    val format = rememberRvFormat()
    val clock = flow.startedAtEpochMs?.let(format::clock) ?: RV_NO_VALUE
    val recomputed = if (flow.recomputed) stringResource(R.string.rv_diag_re_evaluated) + SEPARATOR else ""
    RvRow(
        { RvAppDisc(flow.packageName) },
        (flow.target ?: flow.id) + flow.port?.let { PORT + it }.orEmpty(),
        recomputed + (flow.rule ?: RV_NO_VALUE) + (flow.out?.let { ARROW + outText(it) } ?: ""),
        onClick = onClick,
        titleEnd = { RvEndValue(stringResource(flow.state.label), flow.state.trouble) },
        subtitleEnd = { RvEndSub(stringResource(if (flow.udp) R.string.ui_udp else R.string.ui_tcp) + SEPARATOR + clock) },
        titleLines = 1,
        titleOverflow = TextOverflow.MiddleEllipsis,
        subtitleKeepWords = false,
    )
}

/** A group and its node, or 直連 or 拒絕 alone. */
@Composable
private fun outText(out: RvFlowOut): String = listOfNotNull(out.group.text(), out.node).joinToString(NODE)

/**
 * A flow (doona web's record drawer): the app's disc over the target, the app and transport, and the trace's chips:
 * 完整 or 不完整, and its revision. Then the facts the drawer lists (出站, 節點, 狀態, 規則 and, for a partial trace,
 * 不完整原因, with 規則來源 when honk re-evaluated the rule), 檢視連線 (disabled once the flow has ended), 新增規則 from this
 * flow, and 追蹤: each recorded stage in order, its time since the flow began on its header and its fields under it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RvFlowDetailScreen(flow: RvFlow, onBack: () -> Unit, onConnection: (String) -> Unit, onAddRule: () -> Unit) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val format = rememberRvFormat()
    val target = (flow.target ?: flow.id) + flow.port?.let { PORT + it }.orEmpty()
    RvScrollPage(target, insets, onBack = onBack) { titleBlock ->
        RvPageHeader(
            target,
            titleBlock,
            insets,
            mark = { RvAppDisc(flow.packageName, size = RvSize.headerDisc) },
            caption = { RvCaption(flow.app + SEPARATOR + stringResource(if (flow.udp) R.string.ui_udp else R.string.ui_tcp)) },
            control = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(RvSpace.tight * 2), verticalArrangement = Arrangement.spacedBy(RvSpace.tight * 2)) {
                    if (flow.complete) {
                        RvStatusChip(R.drawable.rv_nodes_ic_check_circle, stringResource(R.string.rv_diag_complete), Rv.colors.positive)
                    } else {
                        RvStatusChip(R.drawable.rv_nodes_ic_warning, stringResource(R.string.rv_diag_partial), Rv.colors.fair)
                    }
                    RvTag(stringResource(R.string.rv_diag_revision, flow.revision))
                }
            },
        )
        RvGutter {
            RvCard {
                RvStatRow(stringResource(R.string.rv_service_outbound), flow.out?.group?.text() ?: RV_NO_VALUE)
                if (flow.out == null || flow.out.node != null) RvStatRow(stringResource(R.string.rv_subs_add_node), flow.out?.node ?: RV_NO_VALUE, valueKeepWords = false)
                RvStatRow(stringResource(R.string.rv_diag_state), stringResource(flow.state.label))
                RvStatRow(stringResource(R.string.mode_rule), flow.rule ?: RV_NO_VALUE, valueKeepWords = false)
                if (flow.recomputed) RvStatRow(stringResource(R.string.rv_diag_rule_source), stringResource(R.string.rv_diag_re_evaluated))
                if (flow.missing.isNotEmpty()) RvStatRow(stringResource(R.string.rv_diag_why_incomplete), flow.missing.map { it.text() }.joinToString(SEPARATOR))
                RvStatRow(stringResource(R.string.rv_diag_started), flow.startedAtEpochMs?.let(format::clock) ?: RV_NO_VALUE)
            }
            flow.connectionId?.let { id ->
                // honk keeps the id after the flow ends, when 連線 no longer has the connection: the row stays, disabled.
                val ended = flow.state == RvFlowState.Closed || flow.state == RvFlowState.Blocked || flow.state == RvFlowState.Failed
                val fade = if (ended) Modifier.graphicsLayer { alpha = RvAlpha.DISABLED } else Modifier
                RvCard { RvDiagNavRow(R.drawable.rv_sym_sync_alt, stringResource(R.string.rv_diag_view_connection), modifier = fade, onClick = if (ended) null else ({ onConnection(id) })) }
            }
            RvCard { RvAddRow(stringResource(R.string.rv_policy_new_rule), onAddRule) }
        }
        if (flow.steps.isNotEmpty()) {
            RvDiagSection(stringResource(R.string.rv_diag_trace))
            RvGutter {
                flow.steps.forEach { step ->
                    RvCard {
                        val clock = step.atEpochMs?.let(format::clock) ?: RV_NO_VALUE
                        val elapsed = step.elapsedUs?.let { stringResource(R.string.rv_diag_microseconds, rvCount(it)) } ?: RV_NO_VALUE
                        RvCardHeader(step.stage.text(), tag = clock + SEPARATOR + elapsed)
                        step.facts.forEach { RvStatRow(it.label.text(), it.value.text(), valueKeepWords = false) }
                    }
                }
            }
        }
    }
}

/**
 * 流量路徑 (doona web's 分流 › 總覽, the topology): the flows honk keeps, grouped by the rule that decided them (or by
 * the device that sent them), the outbound each rule sends to, and the node each group picked, each with its count of
 * flows. A rule's line names its outbound, an outbound's its node, a node's the outbounds that reach it; 直連 and 拒絕
 * end the path.
 */
@Composable
internal fun RvFlowMapScreen(map: RvFlowMap, total: Int, byDevice: Boolean, onByDevice: (Boolean) -> Unit, onBack: () -> Unit) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(R.string.rv_diag_traffic_path)
    RvScrollPage(title, insets, onBack = onBack) { titleBlock ->
        val options = listOf(stringResource(R.string.rv_diag_by_rule), stringResource(R.string.rv_diag_by_device))
        RvPageHeader(title, titleBlock, insets, caption = { RvCaption(pluralStringResource(R.plurals.rv_diag_n_flows, total, total)) }, control = { RvSegmented(options, if (byDevice) 1 else 0, { onByDevice(it == 1) }) })
        // The control stays; the other grouping fades through this one under it.
        RvFadeThrough(byDevice, "flow map", alignment = Alignment.TopCenter) { devices ->
            Column(Modifier.fillMaxWidth()) {
                RvDiagSection(if (devices) stringResource(R.string.rv_diag_devices) else stringResource(R.string.rv_mode_rule))
                RvGutter { RvCard { (if (devices) map.devices else map.rules).forEach { Tile(it) { RvIconDisc(if (devices) R.drawable.rv_sym_apps else R.drawable.rv_sym_rule) } } } }
            }
        }
        RvDiagSection(stringResource(R.string.rv_diag_outbounds))
        RvGutter { RvCard { map.outbounds.forEach { Tile(it) { RvIconDisc(it.glyph ?: R.drawable.rv_sym_account_tree) } } } }
        RvDiagSection(stringResource(R.string.rv_nodes_title))
        RvGutter { RvCard { map.nodes.forEach { Tile(it) { RvFlag(it.place?.flag, RvSize.rowDisc) } } } }
    }
}

/** A tile of the map as a row: its glyph, its name, its line, and its count of flows at the end. */
@Composable
private fun Tile(tile: RvMapTile, leading: @Composable () -> Unit) {
    val n = tile.flows
    RvRow(
        leading,
        tile.title.text(),
        tile.line?.text(),
        titleKeepWords = false,
        subtitleKeepWords = false,
        titleCode = tile.code,
        trailing = { RvEndValue(pluralStringResource(R.plurals.rv_diag_n_flows_short, n, n)) },
    )
}

private const val PORT = ":"
private const val ARROW = " → "
private const val NODE = " › "
