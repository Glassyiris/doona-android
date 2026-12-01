package dev.doona.android.prototype.rv.policy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.doona.android.feature.connections.rvRuleTarget
import dev.doona.android.feature.model.RvMatchKind
import dev.doona.android.feature.policies.RvRuleDraft
import dev.doona.android.feature.policies.RvRuleEditPage

/**
 * 新增規則 as the app opens it from every place that adds a rule (its `RuleEditKey(null)`): the rule page on a new
 * rule to the main node. `rule` is 策略's, `rule:<i>` the i-th open connection's (its destination), `rule-to:<destination>`
 * a diagnostic's, and `rule-hold` 全部規則's, whose button is 暫存. As on the sample's other rule pages, 套用 goes back.
 */
@Composable
internal fun RvNewRulePreview(route: String, pop: () -> Unit) {
    val arg = route.substringAfter(':', "")
    val destination = when (route.substringBefore(':')) {
        // A connection with no name gives its address, which a rule matches as a range, as 連線's 新增規則 does.
        RvPolicyPreviewRoutes.RULE -> arg.toIntOrNull()?.let(RvPolicyData.connections::get)?.let { rvRuleTarget(it.host) }

        RvPolicyEditRoutes.RULE_TO -> arg

        else -> null
    }
    // The kind the app starts from: a range for an address with a prefix, the whole name for a destination, else a suffix.
    val kind = when {
        destination == null -> RvMatchKind.Suffix
        '/' in destination -> RvMatchKind.Cidr
        else -> RvMatchKind.Full
    }
    var draft by remember(route) { mutableStateOf(RvRuleDraft(kind, destination.orEmpty(), RvPolicyData.main.id)) }
    RvRuleEditPage(draft, { draft = it }, onBack = pop, onApply = pop, onDelete = pop, targets = rvSampleTargets, adding = true, holds = route == RvPolicyEditRoutes.RULE_HOLD)
}
