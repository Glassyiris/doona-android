package dev.doona.android.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvDiffFile
import dev.doona.android.designsystem.rv.RvDiffKind
import dev.doona.android.designsystem.rv.RvDiffLine
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.RvActionHaptic
import dev.doona.android.feature.RvRejectHaptic
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.messageRes
import dev.doona.android.feature.model.RvDnsServer
import dev.doona.android.feature.model.RvMatchKind
import dev.doona.android.feature.passing
import dev.doona.android.feature.policies.RvNativeRuleAt
import dev.doona.android.feature.policies.RvRuleDraft
import dev.doona.android.feature.policies.formMatch
import dev.doona.android.feature.policies.hasImplicitDefaultUpstream
import dev.doona.android.feature.policies.insertStatements
import dev.doona.android.feature.policies.isPaused
import dev.doona.android.feature.policies.matchText
import dev.doona.android.feature.policies.paused
import dev.doona.android.feature.policies.place
import dev.doona.android.feature.policies.readUpstreams
import dev.doona.android.feature.policies.ruleCondition
import dev.doona.android.feature.policies.statementAt
import dev.doona.android.feature.policies.withPaused
import dev.doona.android.honk.HonkConfig
import dev.doona.android.honk.HonkDnsRule
import dev.doona.android.honk.HonkDnsRules
import dev.doona.android.honk.HonkSource
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.NativeRouting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What a DNS rule's page shows: the [draft] (null until read), the rule's place in its list and, for a match the form
 * cannot hold, its line ([at]), the config's DNS servers; why a write or the read failed; [done] once a write landed.
 */
@Immutable
internal data class DnsRuleEditUiState(
    val draft: RvDnsRuleDraft? = null,
    val at: RvNativeRuleAt? = null,
    val upstreams: List<RvDnsServer> = emptyList(),
    val writeFailure: Pair<ErrorCode, () -> Unit>? = null,
    val readFailure: ErrorCode? = null,
    val done: Boolean = false,
)

/**
 * A DNS rule's page (DNS 規則 → a statement, or 新增規則 when [ruleId] is null) of the [list] on honk's native API: honk's
 * DNS rules and config read on [io] at start and on 重試. The writes are the rule page's ([RuleEditViewModel]'s): a new
 * statement goes before its list's fallback, or last in the list's block when the fallback is not written.
 */
internal class DnsRuleEditViewModel(
    private val api: NativeApi,
    private val list: RvDnsList,
    private var ruleId: String?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val state = MutableStateFlow(DnsRuleEditUiState())
    private var read: HonkDnsRules? = null
    private var movedTo: Int? = null

    val uiState: StateFlow<DnsRuleEditUiState> = state.asStateFlow()

    init {
        viewModelScope.launch { load() }
    }

    fun retry() {
        viewModelScope.launch { load() }
    }

    fun change(draft: RvDnsRuleDraft) = state.update { it.copy(draft = draft, writeFailure = null) }

    fun apply() {
        val draft = state.value.draft ?: return
        write(::apply) { config, dns ->
            val rule = rule(dns)
            if (rule == null) {
                val anchor = if (list == RvDnsList.Query) dns.requestFallbackAnchor else dns.responseFallbackAnchor
                val fallback = statements(dns).lastOrNull { it.isFallback }?.source ?: anchor?.place
                insertStatements(config, fallback, listOf(paused(draft.match, dnsRuleText(draft, null))), "dns", "routing", if (list == RvDnsList.Query) "request" else "response")
            } else {
                val line = statementAt(config, rule.source)
                val condition = state.value.at?.statement?.let { ruleCondition(if (rule.isPaused) rule.expression else line.code) }
                line.replaced(paused(draft.match, dnsRuleText(draft, condition)))
            }
        }
    }

    fun delete() {
        if (ruleId == null) return state.update { it.copy(done = true) }
        write(::delete) { config, dns ->
            val rule = rule(dns) ?: throw EngineException(ErrorCode.NotFound)
            statementAt(config, rule.source).removed()
        }
    }

    /** 上移 or 下移: the statement to 1-based place [index] in its list, the page then on it there. */
    fun move(index: Int) {
        val other = read?.let(::statements)?.filterNot { it.isFallback }?.getOrNull(index - 1) ?: return
        write({ move(index) }, moveTo = index) { config, dns ->
            val rule = rule(dns) ?: throw EngineException(ErrorCode.NotFound)
            statementAt(config, rule.source).swapped(statementAt(config, other.source))
        }
    }

    private fun write(retry: () -> Unit, moveTo: Int? = null, edit: (HonkConfig, HonkDnsRules) -> Pair<HonkSource, String>) {
        val dns = read ?: return
        state.update { it.copy(writeFailure = null) }
        viewModelScope.launch {
            try {
                val current = withContext(io) {
                    val config = NativeConfig(api).config()
                    if (config.generationId != dns.generationId) return@withContext false
                    val (source, text) = edit(config, dns)
                    NativeConfig(api).replace(source, text)
                    true
                }
                if (!current) {
                    state.update { it.copy(writeFailure = ErrorCode.Busy to this@DnsRuleEditViewModel::retry) }
                    return@launch
                }
                if (moveTo == null) {
                    state.update { it.copy(done = true) }
                } else {
                    movedTo = moveTo
                    load()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state.update { it.copy(writeFailure = error.errorCode() to retry) }
            }
        }
    }

    private suspend fun load() {
        try {
            val (dns, upstreams) = withContext(io) {
                val honk = NativeRouting(api).dnsRules()
                val config = NativeConfig(api).config()
                if (config.generationId != honk.generationId) throw EngineException(ErrorCode.Busy)
                val declared = readUpstreams(api, config).map { RvDnsServer(it.name, it.address) }
                honk.withPaused(config) to declared.ifEmpty { if (hasImplicitDefaultUpstream(config)) listOf(RvDnsServer("default", "")) else emptyList() }
            }
            val rules = statements(dns).filterNot { it.isFallback }
            // honk's ids belong to one reading of its config, so a rule moved is found again by its place.
            val rule = ruleId?.let { (movedTo?.let { rules.getOrNull(it - 1) } ?: rule(dns)) ?: throw EngineException(ErrorCode.NotFound) }
            ruleId = rule?.id
            movedTo = null
            read = dns
            state.update {
                it.copy(
                    draft = rule?.let(::draft) ?: it.draft ?: RvDnsRuleDraft(list, RvRuleDraft(RvMatchKind.Suffix, "", ""), list.actions.first()),
                    at = rule?.let { r -> RvNativeRuleAt(rules.indexOf(r) + 1, rules.size, statement(r)) },
                    upstreams = upstreams,
                    writeFailure = null,
                    readFailure = null,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // A passing failure keeps the draft being edited and what it was read with; any other leaves the failure page.
            val code = error.errorCode()
            if (code.passing && state.value.draft != null) return state.update { it.copy(writeFailure = null, readFailure = code) }
            read = null
            state.update { it.copy(draft = it.draft.takeIf { ruleId == null }, at = null, writeFailure = null, readFailure = code) }
        }
    }

    private fun statements(dns: HonkDnsRules) = if (list == RvDnsList.Query) dns.request else dns.response

    private fun rule(dns: HonkDnsRules): HonkDnsRule? = statements(dns).firstOrNull { it.id == ruleId && !it.isFallback }

    /** [rule] as the form edits it (a match the form cannot hold keeps its text, for 刪除規則 to name). */
    private fun draft(rule: HonkDnsRule): RvDnsRuleDraft {
        val condition = ruleCondition(rule.expression)
        val (kind, value) = formMatch(condition, DOMAIN, ADDRESS) ?: (RvMatchKind.Suffix to condition)
        val row = rvDnsRow(rule, list)
        return RvDnsRuleDraft(list, RvRuleDraft(kind, value, "", enabled = row.enabled), row.action, row.upstream)
    }

    private fun statement(rule: HonkDnsRule): RvDiffFile? = rule.source?.takeIf { formMatch(ruleCondition(rule.expression), DOMAIN, ADDRESS) == null }?.let {
        RvDiffFile(it.file, listOf(listOf(RvDiffLine(RvDiffKind.Same, it.line, rule.expression))))
    }

    companion object {
        fun factory(api: NativeApi, list: RvDnsList, ruleId: String?): ViewModelProvider.Factory = viewModelFactory {
            initializer { DnsRuleEditViewModel(api, list, ruleId) }
        }
    }
}

/** The statement's text: [condition] (a statement's own, or the form's match), the arrow, its action. */
private fun dnsRuleText(draft: RvDnsRuleDraft, condition: String?): String {
    val action = when (draft.action) {
        RvDnsAction.Reject -> "reject"
        RvDnsAction.AsIs -> "asis"
        RvDnsAction.Accept -> "accept"
        RvDnsAction.Upstream -> draft.upstream ?: throw EngineException(ErrorCode.InvalidArgument)
    }
    return "${condition ?: matchText(draft.match.kind, draft.match.value, DOMAIN, ADDRESS)} -> $action"
}

/** A DNS rule's page in the app; it leaves ([onBack]) once a write landed, and a statement's line opens its file. */
@Composable
internal fun DnsRuleEditRoute(api: NativeApi, query: Boolean, ruleId: String?, onBack: () -> Unit, onOpenSource: (String, Int) -> Unit) {
    val list = if (query) RvDnsList.Query else RvDnsList.Response
    val viewModel: DnsRuleEditViewModel = viewModel(factory = DnsRuleEditViewModel.factory(api, list, ruleId))
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(ui.done) { if (ui.done) onBack() }
    // 套用 is felt once honk took it (刪除 confirmed on its sheet's yes), 上移 and 下移 once the page stands on the new place.
    val applied = remember { booleanArrayOf(false) }
    RvActionHaptic(ui.done) { _, now -> HapticFeedbackType.Confirm.takeIf { now && applied[0] } }
    RvActionHaptic(ui.at?.index) { before, now -> HapticFeedbackType.Confirm.takeIf { before != null && now != null } }
    RvRejectHaptic(ui.writeFailure?.first)
    // One page from the first wait on: the title alone, over a failed read's banner, until the rule is read; a read
    // again that failed for a passing reason is its banner over the rule.
    RvDnsRuleEditPage(
        ui.draft.takeIf { ui.readFailure?.passing != false },
        viewModel::change,
        ui.upstreams,
        // A new statement has no place yet: the page then shows no 位置.
        ui.at ?: RvNativeRuleAt(0, 0),
        onBack = onBack,
        onApply = {
            applied[0] = true
            viewModel.apply()
        },
        onDelete = {
            applied[0] = false
            viewModel.delete()
        },
        onMove = viewModel::move,
        onOpenSource = { at -> ui.at?.statement?.source?.let { onOpenSource(it, at.line) } },
        banner = ui.writeFailure?.let { (code, action) ->
            val label = if (action == viewModel::retry) R.string.rv_config_reload else R.string.rv_retry
            RvNotice(RvNoticeKind.Error, stringResource(R.string.rv_config_apply_failed), stringResource(code.messageRes()), stringResource(label), action)
        } ?: ui.readFailure?.let { readBanner(it, viewModel::retry) },
        list = list,
    )
}

/** A query matches its name; a response, its answer's addresses. */
private const val DOMAIN = "qname"
private const val ADDRESS = "ip"
