package dev.doona.android.feature.policies

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.model.CoreNodePlaces
import dev.doona.android.feature.model.NodePlaces
import dev.doona.android.feature.passing
import dev.doona.android.feature.rereads
import dev.doona.android.honk.HonkConfig
import dev.doona.android.honk.HonkGroupConfig
import dev.doona.android.honk.HonkGroupOptions
import dev.doona.android.honk.HonkSource
import dev.doona.android.honk.MemberKind
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.NativeGroupConfig
import dev.doona.android.honk.daeCode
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

/** A member of the group being edited: honk's id and name, a node's flag, or a nested group. */
@Immutable
internal data class RvGroupMember(val id: String, val name: String, val group: Boolean, val flag: String? = null)

/**
 * What the group editor shows: the group's [members] as honk lists them, the nodes and other groups it can
 * take as members ([available]), the file that writes them ([source]), and the group's config as read ([read]) and as
 * changed ([draft]); null until read. Why a write or the read failed; [done], the group's id, once honk took the change
 * (a new id after a rename), or the group is gone.
 */
@Immutable
internal data class GroupEditUiState(
    val members: List<RvGroupMember> = emptyList(),
    val available: List<RvGroupMember> = emptyList(),
    val outbounds: List<String> = emptyList(),
    val source: String? = null,
    val read: HonkGroupConfig? = null,
    val draft: HonkGroupConfig? = null,
    val writeFailure: ErrorCode? = null,
    val readFailure: ErrorCode? = null,
    val done: String? = null,
)

/**
 * The group editor (the group page's 編輯) on honk's native API: it reads the group and `GET /groups/{id}` on [io], and
 * 套用 sends what changed as honk's PATCH. The name, the members and the exit change only where honk's
 * `mutable_config` lists them; elsewhere the page opens their file (owner, q-group-edit-scope 2026-11-26).
 */
internal class GroupEditViewModel(
    private val api: NativeApi,
    private val groupId: String,
    private val places: NodePlaces = CoreNodePlaces,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val state = MutableStateFlow(GroupEditUiState())
    val uiState: StateFlow<GroupEditUiState> = state.asStateFlow()
    private var reading: Job? = null

    init {
        retry()
    }

    /** Reads the group again; what the user changed stays over it. */
    fun retry() = read(state.value.read?.takeIf { state.value.draft != null })

    /**
     * The write banner's 重試: a change honk could not take now is sent again; one that met a change made elsewhere, or
     * that honk may have taken, reads the group again first, keeping what the user changed.
     */
    fun retryWrite() {
        val read = state.value.read
        if (state.value.writeFailure?.rereads == true && read != null && state.value.draft != null) read(read) else apply()
    }

    private fun read(before: HonkGroupConfig? = null) {
        reading?.cancel()
        reading = viewModelScope.launch { load(before) }
    }

    fun change(draft: HonkGroupConfig) = state.update { it.copy(draft = draft) }

    fun apply() {
        val read = state.value.read ?: return
        val draft = state.value.draft ?: return
        state.update { it.copy(writeFailure = null) }
        viewModelScope.launch {
            try {
                val id = withContext(io) { NativeGroupConfig(api).write(groupId, read, draft) }
                state.update { it.copy(done = id) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val code = error.errorCode()
                state.update { if (code == ErrorCode.NotFound) it.copy(done = groupId) else it.copy(writeFailure = code) }
            }
        }
    }

    /**
     * Reads the group; with [before], the config the draft was made on, the draft as it is when the read lands (edits made
     * while it ran included) keeps only the fields the user changed.
     */
    private suspend fun load(before: HonkGroupConfig? = null) {
        try {
            val next = withContext(io) {
                val read = HonkPolicyRead.read(api)
                val group = read.groups.firstOrNull { it.id == groupId } ?: return@withContext GroupEditUiState(done = groupId)
                val nodes = read.nodes(places)
                val config = NativeGroupConfig(api).read(groupId)
                GroupEditUiState(
                    members = group.members.map { RvGroupMember(it.id, it.name, it.kind == MemberKind.Group, nodes[it.id]?.place?.flag) },
                    available = nodes.values.map { RvGroupMember(it.id, it.name, false, it.place.flag) } +
                        read.groups.filter { it.id != groupId }.map { RvGroupMember(it.id, it.name, true) },
                    outbounds = nodes.values.map { it.name } + read.groups.filter { it.id != groupId }.map { it.name },
                    source = groupSource(NativeConfig(api).config(), group.name),
                    read = config,
                    draft = config,
                )
            }
            val draft = state.value.draft
            state.value = if (before == null || next.read == null || draft == null) next else next.copy(draft = kept(next.read, before, draft))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val code = error.errorCode()
            state.update { if (code.passing && it.draft != null) it.copy(writeFailure = null, readFailure = code) else GroupEditUiState(readFailure = code) }
        }
    }

    companion object {
        fun factory(api: NativeApi, groupId: String): ViewModelProvider.Factory = viewModelFactory {
            initializer { GroupEditViewModel(api, groupId) }
        }
    }
}

/** [fresh] with the fields [draft] changed from [before] laid over it. */
private fun kept(fresh: HonkGroupConfig, before: HonkGroupConfig, draft: HonkGroupConfig): HonkGroupConfig {
    fun <T> pick(field: (HonkGroupConfig) -> T): T = if (field(draft) != field(before)) field(draft) else field(fresh)
    return fresh.copy(
        name = pick { it.name },
        policy = pick { it.policy },
        config = HonkGroupOptions(pick { it.config.defaultMemberId }, pick { it.config.finalOutbound }, pick { it.config.memberIds }, pick { it.config.exit }),
    )
}

/** The path of the file whose top-level `group { }` block writes the group [name], else the entry file. */
internal fun groupSource(config: HonkConfig, name: String): String = (groupBlock(config, name)?.first ?: config.main).path

/**
 * Where the group [name] is written: its file and the 0-based lines of its block `name { … }` inside a top-level
 * `group { }`, or null when no file writes it.
 */
internal fun groupBlock(config: HonkConfig, name: String): Pair<HonkSource, IntRange>? {
    val opens = Regex("""(['"]?)${Regex.escape(name)}\1\s*\{.*""")
    config.files.forEach { source ->
        var depth = 0
        var inGroups = false
        var start = -1
        source.content.lines().forEachIndexed { i, line ->
            val code = daeCode(line)
            if (inGroups && depth == 1 && start < 0 && opens.matches(code)) start = i
            if (depth == 0 && code.matches(Regex("""group\s*\{"""))) inGroups = true
            depth += code.count { it == '{' } - code.count { it == '}' }
            if (start >= 0 && depth <= 1) return source to (start..i)
            if (depth <= 0) {
                depth = 0
                inGroups = false
            }
        }
    }
    return null
}

/**
 * Whether the lines [block] of [source] (from [groupBlock]) hold the group alone: no other code follows its closing brace
 * on those lines, such as a second group on the same line or one opening where it closes. Only such a group can be
 * removed or moved by whole lines; otherwise the other code would go with it (as3-01, until honk gives statement ranges).
 */
internal fun groupAlone(source: HonkSource, block: IntRange): Boolean {
    val code = source.content.lines().slice(block).joinToString("\n", transform = ::daeCode)
    var depth = 0
    code.forEachIndexed { i, char ->
        if (char == '{') depth++
        if (char == '}' && --depth == 0) return code.substring(i + 1).isBlank()
    }
    return false
}
