package dev.doona.android.feature.policies

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.designsystem.rv.RvDiffFile
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.config.rvLineDiff
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.model.RvImpact
import dev.doona.android.feature.model.RvRuleSource
import dev.doona.android.feature.model.RvTemplate
import dev.doona.android.honk.HonkConfig
import dev.doona.android.honk.HonkSource
import dev.doona.android.honk.HonkValidation
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeCatalog
import dev.doona.android.honk.NativeConfig
import dev.doona.android.honk.NativeRouting
import dev.doona.android.honk.geoData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What 範本 shows: where the rules come from now ([source]) and doona's templates ([templates]), and where the two
 * switches start ([options], as 策略 shows them), all null until honk is read, and the reason it could not be ([failure]).
 */
@Immutable
internal data class TemplateUiState(
    val source: RvRuleSource? = null,
    val templates: List<RvTemplate>? = null,
    val failure: ErrorCode? = null,
    val options: TemplateOptions? = null,
)

/**
 * 範本: doona's templates, the one honk's routing is, and which need the GeoSite file honk has not loaded, read from
 * honk's config, geodata and DNS rules on [io] at start and on 重試. A failed read keeps the list shown and says so with 重試.
 */
internal class TemplateViewModel(private val api: NativeApi, private val io: CoroutineDispatcher = Dispatchers.IO) : ViewModel() {
    private val state = MutableStateFlow(TemplateUiState())
    private var reading: Job? = null

    val uiState: StateFlow<TemplateUiState> = state.asStateFlow()

    init {
        load()
    }

    /** The banner's 重試: reads again. */
    fun retry() = load()

    private fun load() {
        reading?.cancel()
        reading = viewModelScope.launch {
            try {
                state.value = withContext(io) {
                    val geosite = async { loadsGeosite() }
                    val ads = async { blocksAds(NativeRouting(api).dnsRules()) }
                    val routing = HonkRouting.of(NativeConfig(api).config())
                    val options = TemplateOptions(ads.await(), routing.blockQuic)
                    TemplateUiState(honkRuleSource(routing), HonkTemplates.listed(geosite.await()), options = options)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state.update { it.copy(failure = error.errorCode()) }
            }
        }
    }

    /** Whether honk loaded a GeoSite file; honk with no geodata at all (404) loaded none. */
    private fun loadsGeosite(): Boolean = try {
        api.geoData().assets.any { it.kind == GEOSITE }
    } catch (error: EngineException) {
        if (error.code != ErrorCode.Unsupported) throw error
        false
    }

    companion object {
        fun factory(api: NativeApi): ViewModelProvider.Factory = viewModelFactory {
            initializer { TemplateViewModel(api) }
        }
    }
}

/** 範本's two options, as the configuration will have them. */
internal data class TemplateOptions(val blockAds: Boolean, val blockQuic: Boolean)

/**
 * What the template review shows: the review, null until honk's config is read, a failed 套用's reason, and the changed
 * files and their diffs. [valid] requires a successful check from honk.
 */
internal data class TemplateImpactUiState(
    val impact: RvImpact? = null,
    val failure: ErrorCode? = null,
    val edits: List<Pair<HonkSource, String>> = emptyList(),
    val sourceHashes: Map<String, String> = emptyMap(),
    val diffs: List<RvDiffFile> = emptyList(),
    val valid: Boolean = false,
    val applying: Boolean = false,
) {
    val writable: Boolean get() = edits.isNotEmpty() && edits.all { it.first.writable }
}

/**
 * The review before the template [templateId] replaces the rules, and its 套用: what honk says the text 套用 would write
 * changes ([rvTemplateImpact]) and each file's line diff, with 範本's two [options]. Applying uses the reviewed source hashes; a conflict
 * requires a fresh review, and a text honk's check refuses is not written.
 */
internal class TemplateImpactViewModel(
    private val api: NativeApi,
    private val templateId: String,
    private val options: TemplateOptions,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val state = MutableStateFlow(TemplateImpactUiState())
    private var reading: Job? = null
    private var applying: Job? = null

    val uiState: StateFlow<TemplateImpactUiState> = state.asStateFlow()

    init {
        load()
    }

    fun load() {
        reading?.cancel()
        state.value = TemplateImpactUiState()
        reading = viewModelScope.launch {
            state.value = withContext(io) {
                try {
                    val config = NativeConfig(api).config()
                    val routing = HonkRouting.of(config)
                    val existing = NativeCatalog(api).summaries().mapTo(mutableSetOf()) { it.name }
                    val edits = edits(config, routing, existing)
                    val checked = edits.takeIf { it.isNotEmpty() }?.let { validation(config, it) }
                    val impact = rvTemplateImpact(
                        honkRuleSource(routing),
                        templateId,
                        checked?.diff,
                        checked?.diff?.let { NativeRouting(api).rules() },
                        config.files.map { it.content },
                        edits.firstOrNull { it.first == routing.source }?.second ?: routing.source.content,
                        existing,
                    )
                    TemplateImpactUiState(
                        impact,
                        edits = edits,
                        sourceHashes = config.files.associate { it.id to it.sha256 },
                        diffs = edits.mapNotNull { (source, candidate) -> rvLineDiff(source.path, source.content, candidate)?.firstOrNull() },
                        valid = checked?.valid == true,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    TemplateImpactUiState(failure = error.errorCode())
                }
            }
        }
    }

    private fun edits(config: HonkConfig, routing: HonkRouting, existing: Set<String>): List<Pair<HonkSource, String>> {
        val template = HonkTemplates.text(templateId)
        val native = NativeRouting(api)
        val dns = native.dnsRules()
        val dnsEdit = if (hasDnsRequests(dns)) {
            adsEdit(config, dns, options.blockAds)
        } else {
            val source = routing.source
            source to (source.content + templateDns(template, native.dnsUpstreams(), options.blockAds))
        }
        return routing.withTemplate(template, existing, options.blockQuic, dnsEdit)
    }

    /** honk's check of [edits] in their files' places against the running configuration. */
    private fun validation(config: HonkConfig, edits: List<Pair<HonkSource, String>>): HonkValidation {
        val (main, others) = edits.partition { it.first.id == config.main.id }
        val candidates = listOf(config.main.path to (main.singleOrNull()?.second ?: config.main.content)) +
            others.map { (source, candidate) -> source.path to candidate }
        return NativeConfig(api).validate(candidates, includeDiff = true)
    }

    /** Writes the routing destination first, then the other routing files by path, then any DNS-only edit. Not atomic until honk M7. */
    fun apply(onApplied: () -> Unit) {
        val review = state.value
        if (!review.writable) return
        if (!review.valid) {
            // Nothing is written; 重試 reads and checks again.
            if (review.failure == null) state.update { it.copy(failure = ErrorCode.InvalidArgument) } else load()
            return
        }
        if (applying?.isActive == true) return
        state.update { it.copy(applying = true) }
        applying = viewModelScope.launch {
            try {
                // Leaving the page must not stop between two files.
                val landed = withContext(io + NonCancellable) {
                    val config = NativeConfig(api)
                    val current = config.config().files.associateBy { it.id }
                    val alreadyWritten = if (review.failure == null) {
                        emptySet()
                    } else {
                        review.edits.mapNotNullTo(HashSet()) { (source, candidate) ->
                            source.id.takeIf { current[it]?.content == candidate }
                        }
                    }
                    if (current.keys != review.sourceHashes.keys || review.sourceHashes.any { (id, hash) -> id !in alreadyWritten && current[id]?.sha256 != hash }) {
                        return@withContext false
                    }
                    review.edits.forEach { (source, candidate) -> if (source.id !in alreadyWritten) config.replace(source, candidate) }
                    true
                }
                if (!landed) return@launch load()
                state.update { it.copy(failure = null) }
                onApplied()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state.update { it.copy(failure = error.errorCode()) }
            } finally {
                state.update { it.copy(applying = false) }
            }
        }
    }

    companion object {
        fun factory(api: NativeApi, templateId: String, options: TemplateOptions): ViewModelProvider.Factory = viewModelFactory {
            initializer { TemplateImpactViewModel(api, templateId, options) }
        }
    }
}

private const val GEOSITE = "geosite"
