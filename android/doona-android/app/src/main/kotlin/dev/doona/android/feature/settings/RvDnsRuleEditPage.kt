package dev.doona.android.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvChoiceLine
import dev.doona.android.designsystem.rv.RvDiffAt
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvSectionTitle
import dev.doona.android.designsystem.rv.RvSegmented
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.rvInkStart
import dev.doona.android.feature.model.RvDnsServer
import dev.doona.android.feature.policies.RvDnsServerCard
import dev.doona.android.feature.policies.RvMatchFamily
import dev.doona.android.feature.policies.RvNativeRuleAt
import dev.doona.android.feature.policies.RvRuleDraft
import dev.doona.android.feature.policies.RvRuleForm
import dev.doona.android.feature.policies.RvRuleFormPage

/** A DNS rule being edited: its match and 啟用 as a traffic rule's (no `must`), its [action] and the [upstream] it names. */
@Immutable
internal data class RvDnsRuleDraft(val list: RvDnsList, val match: RvRuleDraft, val action: RvDnsAction, val upstream: String? = null)

/**
 * A DNS rule's page, in the rule page's grammar ([RvRuleFormPage]): 依據 as there (a query matches its name, a response
 * its addresses; a match the form cannot represent opens as its source lines), then 動作 as a slider over the list's
 * three actions with one line on what the chosen one does, and for an upstream the config's DNS servers to pick from
 * ([upstreams]); the card of 啟用 and 刪除規則, then 位置. A [banner] heads the page as on the rule page. Before the
 * first read ([draft] null) the page is the [list]'s title, a failed read's banner alone under it, and the form fades
 * in under the same title once read.
 */
@Composable
internal fun RvDnsRuleEditPage(
    draft: RvDnsRuleDraft?,
    onChange: (RvDnsRuleDraft) -> Unit,
    upstreams: List<RvDnsServer>,
    at: RvNativeRuleAt,
    onBack: () -> Unit,
    onApply: () -> Unit,
    onDelete: () -> Unit,
    onMove: (Int) -> Unit = {},
    onOpenSource: (RvDiffAt) -> Unit = {},
    banner: RvNotice? = null,
    list: RvDnsList = draft?.list ?: RvDnsList.Query,
) {
    val title = stringResource(if (list == RvDnsList.Query) R.string.rv_dns_query_title else R.string.rv_dns_response_title)
    val form = draft?.let { shown ->
        RvRuleForm(title, shown.match, { onChange(shown.copy(match = it)) }, at, must = false, privateLine = R.string.rv_dns_private_line, suffixLine = R.string.rv_policy_match_suffix_line)
    }
    RvRuleFormPage(form, onBack, onApply, onDelete, onMove, onOpenSource, banner, title) { toggles ->
        // The page places this only once the rule is read.
        if (draft != null && form != null) DnsAction(draft, form, onChange, upstreams, at, toggles)
    }
}

/**
 * What follows 依據 on a read rule: a new response's 網域／位址 choice, 動作, the servers an upstream picks from, then the
 * card [toggles] places. The servers fold in and out with their gap as rows do when 動作 changes; the card stays.
 */
@Composable
private fun DnsAction(draft: RvDnsRuleDraft, form: RvRuleForm, onChange: (RvDnsRuleDraft) -> Unit, upstreams: List<RvDnsServer>, at: RvNativeRuleAt, toggles: @Composable () -> Unit) {
    if (draft.list == RvDnsList.Response && at.statement == null) {
        RvGutter { RvMatchFamily(form.draft, form.onChange) }
    }
    RvSectionTitle(stringResource(R.string.rv_dns_action), Modifier.padding(horizontal = RvSpace.gutter))
    ActionField(draft) { action -> onChange(draft.copy(action = action, upstream = draft.upstream ?: upstreams.firstOrNull()?.name)) }
    RvItems(listOf(if (draft.action == RvDnsAction.Upstream) DnsPart.Servers else DnsPart.Gap), { it }) { part ->
        when (part) {
            DnsPart.Servers -> Column {
                RvSectionTitle(stringResource(R.string.rv_config_dns_servers), Modifier.padding(horizontal = RvSpace.gutter))
                RvGutter { RvDnsServerCard(upstreams, draft.upstream) { onChange(draft.copy(upstream = it)) } }
                Spacer(Modifier.height(RvSpace.cardGap))
            }

            // No list of servers between: the card keeps the gap a section's title would open above it.
            DnsPart.Gap -> Spacer(Modifier.height(RvSpace.sectionAbove))
        }
    }
    RvGutter { toggles() }
}

/** What stands between 動作 and the card of 啟用 and 刪除規則. */
private enum class DnsPart { Servers, Gap }

/** The list's three actions on the slider, and the line under it on what the chosen one does. */
@Composable
private fun ActionField(draft: RvDnsRuleDraft, onAction: (RvDnsAction) -> Unit) {
    val actions = draft.list.actions
    Column(Modifier.padding(horizontal = RvSpace.gutter)) {
        RvSegmented(actions.map { stringResource(rvDnsActionLabel(draft.list, it)) }, actions.indexOf(draft.action), { onAction(actions[it]) })
        Spacer(Modifier.height(RvSpace.controlStack))
        val line = stringResource(line(draft.list, draft.action))
        RvChoiceLine(line, Modifier.rvInkStart(line, Rv.type.rowSub))
    }
}

/** The list's three actions, in the slider's order. */
internal val RvDnsList.actions: List<RvDnsAction>
    get() = when (this) {
        RvDnsList.Query -> listOf(RvDnsAction.Reject, RvDnsAction.AsIs, RvDnsAction.Upstream)
        RvDnsList.Response -> listOf(RvDnsAction.Accept, RvDnsAction.Reject, RvDnsAction.Upstream)
    }

@StringRes
private fun line(list: RvDnsList, action: RvDnsAction): Int = when (action) {
    RvDnsAction.Reject -> if (list == RvDnsList.Query) R.string.rv_dns_query_reject_line else R.string.rv_dns_response_reject_line
    RvDnsAction.AsIs -> R.string.rv_dns_query_original_line
    RvDnsAction.Accept -> R.string.rv_dns_response_accept_line
    RvDnsAction.Upstream -> if (list == RvDnsList.Query) R.string.rv_dns_query_server_line else R.string.rv_dns_response_requery_line
}
