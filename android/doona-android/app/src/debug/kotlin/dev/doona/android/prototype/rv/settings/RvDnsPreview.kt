package dev.doona.android.prototype.rv.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.doona.android.designsystem.rv.RvDiffFile
import dev.doona.android.designsystem.rv.RvDiffKind
import dev.doona.android.designsystem.rv.RvDiffLine
import dev.doona.android.designsystem.rv.RvListEdit
import dev.doona.android.feature.model.RvDnsServer
import dev.doona.android.feature.model.RvMatchKind
import dev.doona.android.feature.model.RvSettingsState
import dev.doona.android.feature.policies.RvNativeRuleAt
import dev.doona.android.feature.policies.RvRuleDraft
import dev.doona.android.feature.settings.DnsUiState
import dev.doona.android.feature.settings.RvDnsAction
import dev.doona.android.feature.settings.RvDnsCustomSheet
import dev.doona.android.feature.settings.RvDnsList
import dev.doona.android.feature.settings.RvDnsLists
import dev.doona.android.feature.settings.RvDnsRuleDraft
import dev.doona.android.feature.settings.RvDnsRuleEditPage
import dev.doona.android.feature.settings.RvDnsRulesPage
import dev.doona.android.feature.settings.RvDnsScreen
import dev.doona.android.feature.settings.RvDnsServersPage
import dev.doona.android.prototype.rv.DNS
import dev.doona.android.prototype.rv.config.RV_DNS_FILE
import dev.doona.android.prototype.rv.config.RV_DNS_FIRST_LINE
import dev.doona.android.prototype.rv.config.RV_DNS_RESPONSE_LINE
import dev.doona.android.prototype.rv.config.RvConfigPreviewRoutes
import dev.doona.android.prototype.rv.config.rvConfigTexts
import dev.doona.android.prototype.rv.policy.RvNativeSample

/**
 * DNS and the pages it opens, as the app's settings entries push them: DNS 伺服器 (`dns-servers`), DNS 規則
 * (`dns-rules`) and a statement's page (`dns-rule:<list>:<i>`, or `dns-rule:<list>` for a new one).
 */
internal object RvDnsPreviewRoutes {
    const val SERVERS = "dns-servers"
    const val RULES = "dns-rules"
    const val RULE = "dns-rule"
    val all = setOf(DNS, SERVERS, RULES, RULE)
}

/** The page at [route] ([RvDnsPreviewRoutes]) on dns.dae's sample servers and lists; DNS itself on [settings]' server. */
@Composable
internal fun RvDnsPreview(route: String, settings: RvSettingsState, onSettings: (RvSettingsState) -> Unit, push: (String) -> Unit, pop: () -> Unit) {
    val r = RvDnsPreviewRoutes
    val rules = { push(r.RULES) }
    when (route.substringBefore(':')) {
        r.SERVERS -> ServersPage(pop)

        r.RULES -> RulesPage(push, pop)

        r.RULE -> RulePage(route.substringAfter(':'), push, pop)

        else -> {
            var custom by remember { mutableStateOf(DnsUiState(listOfNotNull(settings.dns?.address))) }
            RvDnsScreen(settings.dns, { onSettings(settings.copy(dns = it)) }, pop, onCustom = { custom = custom.copy(customOpen = true) }, onServers = { push(r.SERVERS) }, onRules = rules)
            // The sample has no core to check a typed server, so 儲存 closes the sheet as a server honk took would.
            RvDnsCustomSheet(custom, { custom = custom.copy(customText = it) }, { custom = custom.copy(customOpen = false) }, { custom = custom.copy(customOpen = false) })
        }
    }
}

/**
 * DNS 規則 on dns.dae's lists: a statement opens its page (a fallback, nothing, as in the app), 新增規則 a new one's,
 * and a removed statement goes. A statement's route names its place in dns.dae's lists, whatever went before it.
 */
@Composable
private fun RulesPage(push: (String) -> Unit, pop: () -> Unit) {
    val all = RvNativeSample.dnsLists
    var lists by remember { mutableStateOf(all) }
    fun rows(from: RvDnsLists, list: RvDnsList) = if (list == RvDnsList.Query) from.query else from.response
    RvDnsRulesPage(
        lists,
        pop,
        onOpen = { list, i ->
            val row = rows(lists, list)[i]
            if (row.source != null) push("${RvDnsPreviewRoutes.RULE}:${list.name}:${rows(all, list).indexOf(row)}")
        },
        onAdd = { push("${RvDnsPreviewRoutes.RULE}:${it.name}") },
        edit = RvListEdit({}, onRemove = { at ->
            val list = RvDnsList.valueOf(at.substringBefore(':'))
            val gone = rows(lists, list).filterIndexed { i, _ -> i != at.substringAfter(':').toInt() }
            lists = if (list == RvDnsList.Query) lists.copy(query = gone) else lists.copy(response = gone)
        }),
    )
}

/** DNS 伺服器 on dns.dae's servers: 新增伺服器 adds the one typed, and a removed server goes. */
@Composable
private fun ServersPage(pop: () -> Unit) {
    var servers by remember { mutableStateOf(RvNativeSample.dnsServers) }
    var adding by remember { mutableStateOf<RvDnsServer?>(null) }
    RvDnsServersPage(
        servers,
        pop,
        edit = RvListEdit({ adding = RvDnsServer("", "") }, onRemove = { name -> servers = servers.filterNot { it.name == name } }),
        adding = adding,
        onAdding = { adding = it },
        onCreate = {
            servers = servers + it
            adding = null
        },
    )
}

/**
 * A DNS statement's page at [at] (`<list>:<i>`, or `<list>` for a new statement): the statement as dns.dae writes it,
 * its line opening the file there; 套用, 刪除 and back return to DNS 規則.
 */
@Composable
private fun RulePage(at: String, push: (String) -> Unit, pop: () -> Unit) {
    val list = RvDnsList.valueOf(at.substringBefore(':'))
    val index = at.substringAfter(':', "").toIntOrNull()
    val rows = if (list == RvDnsList.Query) RvNativeSample.dnsLists.query else RvNativeSample.dnsLists.response
    val start = index?.let { dnsDraft(list, it) } ?: RvDnsRuleDraft(list, RvRuleDraft(RvMatchKind.Suffix, "", ""), RvDnsAction.Upstream, RvNativeSample.upstreams.first().name)
    var draft by remember(at) { mutableStateOf(start) }
    val line = (if (list == RvDnsList.Query) RV_DNS_FIRST_LINE else RV_DNS_RESPONSE_LINE) + (index ?: 0)
    val statement = index?.let { RvDiffFile(RV_DNS_FILE, listOf(listOf(RvDiffLine(RvDiffKind.Same, line, rvConfigTexts.getValue(RV_DNS_FILE).lines()[line - 1])))) }
    val placed = rows.size - 1
    RvDnsRuleEditPage(
        draft,
        { draft = it },
        RvNativeSample.upstreams,
        if (index == null) RvNativeRuleAt(0, 0) else RvNativeRuleAt(index + 1, placed, statement),
        onBack = pop,
        onApply = pop,
        onDelete = pop,
        onOpenSource = { push("${RvConfigPreviewRoutes.FILE}:$RV_DNS_FILE#${it.line}") },
    )
}

/** Statement [i] of [list] as the sample's drafts hold it; geosite:cn, which the form cannot name, as its server alone. */
private fun dnsDraft(list: RvDnsList, i: Int): RvDnsRuleDraft {
    val sample = RvNativeSample
    if (list == RvDnsList.Response) return sample.dnsPrivate
    return listOf(sample.dnsAds, sample.dnsQuery.copy(match = RvRuleDraft(RvMatchKind.Suffix, "", "")), sample.dnsQuery, sample.dnsAsIs)[i]
}
