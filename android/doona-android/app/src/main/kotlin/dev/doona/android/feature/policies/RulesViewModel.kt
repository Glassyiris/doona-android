package dev.doona.android.feature.policies

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.model.CoreNodePlaces
import dev.doona.android.feature.model.NodePlaces
import dev.doona.android.feature.model.RV_BLOCK
import dev.doona.android.feature.model.RvPolicyGroup
import dev.doona.android.feature.model.RvPolicyRule
import dev.doona.android.feature.model.RvRuleEnd
import dev.doona.android.feature.model.RvRuleState
import dev.doona.android.honk.HonkSource
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.NativeRouting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why the rules cannot be listed: honk's files did not load, or reading them failed with [code]. */
internal sealed interface RulesFailure {
    data object Parse : RulesFailure

    data class Read(val code: ErrorCode) : RulesFailure
}

/**
 * What 全部規則 shows: every rule in order ([rules], honk's ids in [ids], null for a paused rule, which honk does not
 * list), or why it cannot ([failure]); [loading]
 * until the first read ends. A failed read keeps the rules last read under its banner, and none before the first read.
 * [writeFailure] says why a removal, a pause or 套用 did not land. [pending] are the rules 新增 holds for one 套用, which
 * is [applying] while it is on its way.
 */
@Immutable
internal data class RulesUiState(
    val loading: Boolean = true,
    val rules: List<RvPolicyRule> = emptyList(),
    val ids: List<String?> = emptyList(),
    val failure: RulesFailure? = null,
    val writeFailure: ErrorCode? = null,
    val pending: List<RvPolicyRule> = emptyList(),
    val applying: Boolean = false,
)

/**
 * 全部規則: every rule honk runs, in evaluation order with its fallback last, drawn through honk's groups as 策略's card
 * draws its first rows. When honk's last reload left its files unloaded, the rules it runs are not the ones written, so
 * none are listed. [load] reads on [io], at start, after its own writes and on 重試. A removal deletes the rule's line
 * from the file honk names, a pause keeps it as a comment; paused rules are read back from those comments
 * ([pausedRules]) and listed 已停用 where they are written, and turning one on writes its line back. A rule from 新增 is
 * held ([hold]) until 套用 writes every held rule in one change before the fallback (owner, q-rule-draft 2026-11-29).
 */
internal class RulesViewModel(
    private val api: NativeApi,
    private val places: NodePlaces = CoreNodePlaces,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val state = MutableStateFlow(RulesUiState())
    val uiState: StateFlow<RulesUiState> = state.asStateFlow()
    private var reading: Job? = null
    private var entries: Pair<String, List<HonkRuleEntry>>? = null
    private var failedWrite: (() -> Unit)? = null
    private var seen: Pair<HonkPolicyRead, Map<String, RvPolicyGroup>>? = null
    private var held: List<String> = emptyList()

    /** The last 套用's edit of the fallback's file, kept until it lands: a 套用 after an unconfirmed one must not add the rules again. */
    private var heldEdit: Pair<HonkSource, String>? = null

    init {
        load()
    }

    /** The banner's 重試: reads again. */
    fun retry() {
        failedWrite = null
        state.update { it.copy(writeFailure = null) }
        load()
    }

    fun retryWrite() {
        failedWrite?.invoke()
    }

    fun load() {
        reading?.cancel()
        reading = viewModelScope.launch {
            val next = read()
            state.update { next.copy(writeFailure = it.writeFailure, pending = it.pending, applying = it.applying) }
        }
    }

    /** Deletes the rule at [index]. */
    fun remove(index: Int) = write(index) { it.removed() }

    /** Pauses the rule at [index], or turns a paused one on again (its long-press menu's 停用 and 啟用). */
    fun toggle(index: Int) = write(index) { it.toggled() }

    /**
     * The edit mode's drag: the rule at [from] to [to]'s place, past the rules between; the fallback stays last. Its line
     * moves in its file with its comment lines ([HonkStatementAt.movedPast]); a move between files is refused. The list
     * shows the new order at once, and a later tap's index is in that order, until honk's next read replaces it.
     */
    fun move(from: Int, to: Int) {
        val (generation, rows) = entries ?: return
        if (from == to || maxOf(from, to) >= rows.lastIndex) return
        entries = generation to rows.moved(from, to)
        state.update { it.copy(rules = it.rules.moved(from, to), ids = it.ids.moved(from, to)) }
        write(generation) { config ->
            val moved = statement(config, rows[from]).at
            val rules = rows.mapNotNull { it.at?.takeIf { at -> at.sourceId == moved.source.id }?.line }.toSet()
            moved.movedPast(statement(config, rows[to]).at, rules)
        }
    }

    /** Holds [draft], a new rule, for the next 套用: its line goes after the rules held before it. False before a read. */
    fun hold(draft: RvRuleDraft): Boolean {
        val (read, groups) = seen ?: return false
        held = held + paused(draft, ruleText(draft, null, read))
        heldEdit = null
        failedWrite = null
        state.update { it.copy(pending = it.pending + heldRow(draft, groups), writeFailure = null) }
        return true
    }

    /** 套用 N 條: one change of the fallback's file with every held rule before the fallback; they stay held until it lands. */
    fun applyHeld() {
        val (generation, _) = entries ?: return
        val (read, _) = seen ?: return
        if (held.isEmpty() || state.value.applying) return
        val lines = held
        state.update { it.copy(applying = true) }
        write(generation, heldEdit, landed = { discard() }) { config ->
            insertStatements(config, read.rules.rules.lastOrNull { it.isFallback }?.source ?: read.rules.fallback.source, lines, "routing").also { heldEdit = it }
        }
    }

    /** 捨棄暫存的規則, except while 套用 is on its way. */
    fun discard() {
        if (state.value.applying) return
        held = emptyList()
        heldEdit = null
        failedWrite = null
        state.update { it.copy(pending = emptyList(), writeFailure = null) }
    }

    private fun write(index: Int, edit: (Statement) -> Pair<HonkSource, String>) {
        val (generation, rows) = entries ?: return
        val entry = rows.getOrNull(index)?.takeUnless { it is HonkRuleEntry.Loaded && it.rule.isFallback } ?: return
        write(generation) { config -> edit(statement(config, entry)) }
    }

    private fun statement(config: dev.doona.android.honk.HonkConfig, entry: HonkRuleEntry) = when (entry) {
        is HonkRuleEntry.Loaded -> Statement(statementAt(config, entry.rule.source, entry.rule.expression), null)
        is HonkRuleEntry.Paused -> Statement(pausedAt(config, entry.rule), entry.rule.expression)
    }

    private fun write(generation: String, prepared: Pair<HonkSource, String>? = null, landed: () -> Unit = {}, candidate: (dev.doona.android.honk.HonkConfig) -> Pair<HonkSource, String>) {
        failedWrite = null
        state.update { it.copy(writeFailure = null) }
        viewModelScope.launch {
            var edit = prepared
            try {
                val current = withContext(io) {
                    val native = NativeConfig(api)
                    val config = native.config()
                    if (prepared != null && config.sources.firstOrNull { it.id == prepared.first.id }?.content == prepared.second) return@withContext true
                    if (config.generationId != generation) return@withContext false
                    val (source, text) = candidate(config).also { edit = it }
                    native.replace(source, text)
                    true
                }
                state.update { it.copy(applying = false) }
                if (current) {
                    landed()
                } else {
                    failedWrite = ::retry
                    state.update { it.copy(writeFailure = ErrorCode.Busy) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failedWrite = { write(generation, edit, landed, candidate) }
                state.update { it.copy(applying = false, writeFailure = error.errorCode()) }
            }
            load()
        }
    }

    private suspend fun read(): RulesUiState = try {
        withContext(io) {
            if (NativeRouting(api).sourcesRejected()) {
                RulesUiState(loading = false, failure = RulesFailure.Parse)
            } else {
                val read = HonkPolicyRead.read(api)
                val config = NativeConfig(api).config()
                if (config.generationId != read.rules.generationId) throw EngineException(ErrorCode.Busy)
                val entries = withPaused(read.rules.rules, pausedRules(config)).also { this@RulesViewModel.entries = config.generationId to it }
                val groups = read.policyGroups(read.nodes(places))
                seen = read to groups
                val rules = read.policyRules(groups, entries)
                RulesUiState(loading = false, rules = rules, ids = entries.map { (it as? HonkRuleEntry.Loaded)?.rule?.id })
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        RulesUiState(loading = false, rules = state.value.rules, ids = state.value.ids, failure = RulesFailure.Read(error.errorCode()))
    }

    /** A rule's line, with the rule text when it is paused ([paused]). */
    private class Statement(val at: HonkStatementAt, val paused: String?) {
        fun removed() = at.removed()

        fun toggled() = at.replaced(paused ?: PAUSED + at.code)
    }

    companion object {
        private fun <T> List<T>.moved(from: Int, to: Int) = toMutableList().apply { add(to, removeAt(from)) }

        /** A held rule as the pending card lists it. */
        private fun heldRow(draft: RvRuleDraft, groups: Map<String, RvPolicyGroup>) = RvPolicyRule(
            rvRuleMatch(matchText(draft.kind, draft.value)),
            groups[draft.targetId],
            null,
            if (draft.enabled) RvRuleState.On else RvRuleState.Off,
            if (draft.targetId == RV_BLOCK) RvRuleEnd.Reject else RvRuleEnd.Direct,
        )

        fun factory(api: NativeApi): ViewModelProvider.Factory = viewModelFactory {
            initializer { RulesViewModel(api) }
        }
    }
}
