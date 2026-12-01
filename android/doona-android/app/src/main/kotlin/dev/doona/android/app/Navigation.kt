package dev.doona.android.app

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.navigation3.runtime.NavKey
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RV_NAV
import dev.doona.android.designsystem.rv.RV_NAV_ACTIVITY
import dev.doona.android.designsystem.rv.RV_NAV_CONNECTIONS
import dev.doona.android.designsystem.rv.RV_NAV_POLICY
import dev.doona.android.designsystem.rv.RV_NAV_SETTINGS
import dev.doona.android.designsystem.rv.RvNavItem
import dev.doona.android.feature.diagnostics.RvDiagPageKind
import kotlinx.serialization.Serializable
import dev.doona.android.icons.R as IconsR

/**
 * A back stack key, one per page (plan §2.3). Keys are saved across process death under their class names, so they
 * carry ids (and a page's opening flag) only, never engine data: a page reads what it shows from the engine by the id. Sealed, so every key is
 * known to the serialization test; a new page adds its key here.
 */
@Serializable
sealed interface AppKey : NavKey

@Serializable
data object ActivityKey : AppKey

@Serializable
data object PoliciesKey : AppKey

@Serializable
data object SettingsKey : AppKey

@Serializable
data object ConnectionsKey : AppKey

/** One open connection's page, by honk's connection id. */
@Serializable
data class ConnectionKey(val connectionId: String) : AppKey

/** 流量詳情, opened on 上傳 when [upload], on 下載 otherwise. */
@Serializable
data class TrafficKey(val upload: Boolean = false) : AppKey

@Serializable
data object StatsKey : AppKey

@Serializable
data object NodesKey : AppKey

@Serializable
data object NodeSearchKey : AppKey

@Serializable
data class NodeKey(val nodeId: String) : AppKey

@Serializable
data class GroupKey(val groupId: String) : AppKey

/** The group editor (the group page's 編輯) of honk's group [groupId]. */
@Serializable
data class GroupEditKey(val groupId: String) : AppKey

/**
 * A page that is a step of the page [parent] names: pushed and popped as any page, with its own saved state, but on
 * the ViewModels of [parent] (and of its parent, for a step of a step), so a draft made there is the one it changes
 * ([RvNavHost]). [parent] is worked out from the key's ids, never saved.
 */
sealed interface StepKey : AppKey {
    val parent: AppKey
}

/** 新增群組, from 策略's 新增: a step of 策略, whose profile it reads and which holds its draft. */
@Serializable
data object GroupNewKey : StepKey {
    override val parent: AppKey get() = PoliciesKey
}

/** 新增成員 of the editor of honk's group [groupId], or of 新增群組 when it is null. */
@Serializable
data class GroupMembersKey(val groupId: String?) : StepKey {
    override val parent: AppKey get() = groupEditor(groupId)
}

/** The picker of [option] (an [RvGroupOption][dev.doona.android.feature.policies.RvGroupOption] name) of the editor of honk's group [groupId], or of 新增群組 when it is null. */
@Serializable
data class GroupOptionKey(val groupId: String?, val option: String) : StepKey {
    override val parent: AppKey get() = groupEditor(groupId)
}

private fun groupEditor(groupId: String?): AppKey = groupId?.let(::GroupEditKey) ?: GroupNewKey

@Serializable
data object MainNodeChoiceKey : AppKey

@Serializable
data object RulesKey : AppKey

/**
 * A rule's page, from 全部規則: honk's rule [ruleId], or a new rule (新增規則) when it is null, its match filled with a
 * connection's [destination] when it comes from that connection's page.
 */
@Serializable
data class RuleEditKey(val ruleId: String?, val destination: String? = null) : AppKey

@Serializable
data object TemplateKey : AppKey

@Serializable
data object ServiceRulesKey : AppKey

@Serializable
data class TemplateImpactKey(val templateId: String) : AppKey

@Serializable
data object EffectiveConfigKey : AppKey

/** 路由測試, from 生效設定. */
@Serializable
data object RouteTraceKey : AppKey

/** 設定檔, the configuration's overview. */
@Serializable
data object ConfigKey : AppKey

@Serializable
data object ConfigTemplateKey : AppKey

@Serializable
data object ConfigSkippedKey : AppKey

/** The source editor of the file at [path], relative to the entry, open at [line] (0: the top). */
@Serializable
data class ConfigSourceKey(val path: String, val line: Int = 0) : AppKey

/** 檢視變更's diff, a step of the source editor ([ConfigSourceKey] of [path] and [line]) whose draft it shows. */
@Serializable
data class ConfigDiffKey(val path: String, val line: Int = 0) : StepKey {
    override val parent: AppKey get() = ConfigSourceKey(path, line)
}

@Serializable
data object ConfigHistoryKey : AppKey

@Serializable
data class ConfigRevisionKey(val rev: Long) : AppKey

@Serializable
data object SubscriptionsKey : AppKey

@Serializable
data object SubAddKey : AppKey

@Serializable
data class SubDetailKey(val subscriptionId: String) : AppKey

@Serializable
data object PerAppKey : AppKey

@Serializable
data object ReportKey : AppKey

@Serializable
data object AboutKey : AppKey

@Serializable
data object LanguageKey : AppKey

@Serializable
data object IntervalKey : AppKey

@Serializable
data object LabKey : AppKey

@Serializable
data object ThemeKey : AppKey

@Serializable
data object DnsKey : AppKey

/** DNS 伺服器, from 設定 › DNS. */
@Serializable
data object DnsServersKey : AppKey

/** DNS 規則, from 設定 › DNS and from a DNS server removal refused because rules name it. */
@Serializable
data object DnsRulesKey : AppKey

/** A DNS rule's page, from DNS 規則: in honk's [list] (`request` or `response`), honk's [ruleId], or a new rule when null. */
@Serializable
data class DnsRuleEditKey(val list: String, val ruleId: String?) : AppKey

/** 診斷's 總覽, from 設定's advanced group. */
@Serializable
data object DiagnosticsKey : AppKey

/** One page 總覽 opens, by its [RvDiagPageKind][dev.doona.android.feature.diagnostics.RvDiagPageKind] name. */
@Serializable
data class DiagPageKey(val page: String) : AppKey

/** 流量路徑, a step of 流量記錄, whose flows it maps. */
@Serializable
data object DiagFlowMapKey : StepKey {
    override val parent: AppKey get() = DiagPageKey(RvDiagPageKind.Flows.name)
}

/** A record of DNS 記錄, a step of that page, by its [index] in the pages it holds. */
@Serializable
data class DnsRecordKey(val index: Int) : StepKey {
    override val parent: AppKey get() = DiagPageKey(RvDiagPageKind.DnsLog.name)
}

/** A flow of 流量記錄, by honk's [flowId]. */
@Serializable
data class FlowKey(val flowId: String) : AppKey

@Serializable
data object LogLevelKey : AppKey

@Serializable
data object GeoIntervalKey : AppKey

@Serializable
data object LicensesKey : AppKey

/** 其他元件 on 授權: the components no curated row covers. */
@Serializable
data object OtherLicensesKey : AppKey

/** One licence's text, by its place in 授權's list. */
@Serializable
data class LicenseTextKey(val index: String) : AppKey

/**
 * The tabs of the floating nav, each with its root key and its id in the RV library's bar ([navId], an `RV_NAV_*`
 * value). 活動 is always the bottom of the back stack.
 * [label] and [icon] are the old hub bar's, which the old pages' screenshot frame ([DoonaAppShell]) still draws.
 */
enum class Tab(val key: NavKey, internal val navId: Int, @StringRes val label: Int, @DrawableRes val icon: Int) {
    // Each tab shows its first page's icon (doona `src/shell/HubBar.tsx:33`, `src/shell/registry.ts`).
    Activity(ActivityKey, RV_NAV_ACTIVITY, R.string.hub_activity, IconsR.drawable.sym_speed),
    Policies(PoliciesKey, RV_NAV_POLICY, R.string.nav_policies, IconsR.drawable.sym_share),
    Connections(ConnectionsKey, RV_NAV_CONNECTIONS, R.string.rv_nav_connections, IconsR.drawable.sym_sync_alt),
    Settings(SettingsKey, RV_NAV_SETTINGS, R.string.hub_settings, IconsR.drawable.sym_description),
}

/** The floating nav's tabs in the app: RV's bar in its own order, without the tabs the app does not ship. */
internal val APP_NAV: List<RvNavItem> = RV_NAV.filter { item -> Tab.entries.any { it.navId == item.id } }

/**
 * The tab [backStack] is on, by position: the tab root directly above 活動, or 活動 itself. A page pushed from a tab
 * keeps that tab current, even one whose key is another tab's root (a page on 策略 opening 設定's key).
 */
fun currentTab(backStack: List<NavKey>): Tab = backStack.getOrNull(1)?.let(::tabOf) ?: Tab.Activity

/** The tab [key] is the root of, or null for a page pushed onto a tab. */
fun tabOf(key: NavKey): Tab? = Tab.entries.firstOrNull { it.key == key }

/**
 * Pops [key] only while it is on top, and never the root: a page that asks to leave twice, such as a second back
 * while its exit animates, must not pop the page underneath.
 */
fun MutableList<NavKey>.pop(key: NavKey) {
    if (size > 1 && last() == key) removeAt(lastIndex)
}

/**
 * Exit through home: switching tabs drops every page above 活動, so back from another tab returns to 活動 and back
 * from 活動 leaves the app. Selecting the current tab again returns to its root.
 */
fun MutableList<NavKey>.selectTab(tab: Tab) {
    while (size > 1) removeAt(lastIndex)
    if (tab != Tab.Activity) add(tab.key)
}

/**
 * Tapping the current tab again: pops every page above that tab's root and returns true, or returns false on the root
 * itself, where the bar scrolls the page to its top instead.
 */
fun MutableList<NavKey>.reselectTab(): Boolean {
    val root = if (currentTab(this) == Tab.Activity) 1 else 2
    if (size <= root) return false
    while (size > root) removeAt(lastIndex)
    return true
}

/** [selectTab] by the RV bar's id ([RvNavItem.id]); an id the app does not ship changes nothing. */
internal fun MutableList<NavKey>.selectTab(navId: Int) {
    Tab.entries.firstOrNull { it.navId == navId }?.let { selectTab(it) }
}

/**
 * Leaves the group editor [key] once honk took its change, the group now [id]: a rename gives the group a new id, and
 * the group page under the editor follows it, so back from there lands under that group.
 */
fun MutableList<NavKey>.leaveGroupEditor(key: GroupEditKey, id: String) {
    pop(key)
    val page = lastIndexOf(GroupKey(key.groupId))
    if (page >= 0 && id != key.groupId) this[page] = GroupKey(id)
}

/**
 * Pushes [key] unless it is already on top, so a double tap opens one page. A key already lower in the stack is not
 * pushed twice: the stack pops back to it, since two entries with one key would share their saved state.
 */
fun MutableList<NavKey>.push(key: NavKey) {
    val at = indexOf(key)
    if (at < 0) {
        add(key)
    } else {
        while (lastIndex > at) removeAt(lastIndex)
    }
}
