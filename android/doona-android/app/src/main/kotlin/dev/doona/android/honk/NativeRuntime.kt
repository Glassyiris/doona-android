package dev.doona.android.honk

import dev.doona.android.engine.Mode
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.OffsetDateTime

/**
 * honk's runtime counters through its native API: the traffic it sees now, the samples it keeps of it, the bytes per
 * outbound and the bytes per hour it stores. honk keeps at most [HISTORY_SECONDS] of samples and starts every counter
 * but the hourly usage again when it restarts. Every call blocks in [NativeApi]: run them on `Dispatchers.IO`.
 */
internal class NativeRuntime(private val api: NativeApi) {
    fun traffic(): RuntimeTraffic = api.read("GET", "/api/v1/runtime", RuntimeDto.serializer()).traffic.toTraffic()

    /**
     * Samples in the last [seconds] (at most [HISTORY_SECONDS]), oldest first, thinned to [MAX_POINTS] with each
     * direction's peak. Android samples a running tunnel every second in the foreground and every minute in the
     * background; Standby adds no samples. Use the returned timestamps rather than assuming one sample per second.
     */
    fun history(seconds: Int): TrafficHistory =
        api.read("GET", "/api/v1/runtime/traffic/history?window_seconds=$seconds&max_points=${minOf(seconds, MAX_POINTS)}", TrafficHistoryDto.serializer()).toHistory()

    /** The bytes each outbound carried since honk's counters started, in honk's order. */
    fun outbounds(): List<OutboundTraffic> = api.read("GET", "/api/v1/runtime/outbounds", OutboundsDto.serializer()).outbounds.map(OutboundDto::toOutbound)

    /** The bytes honk stored per UTC hour, oldest first, over the last [days] (all retained days when null); a 404 when it stores none. */
    fun usage(days: Int? = null): HonkUsage {
        val query = days?.let { "&days=$it" }.orEmpty()
        return api.read("GET", "/api/v1/x-honk/runtime/usage?granularity=hour$query", HonkUsage.serializer())
    }

    /** honk's DNS counters since it started counting. */
    fun dnsStats(): HonkDnsStats = api.read("GET", "/api/v1/x-honk/dns/stats", HonkDnsStats.serializer())

    /** The mode honk runs and the target Global is pinned to; a 404 while honk has no runtime that publishes it. */
    fun mode(): HonkRuntimeMode = api.read("GET", MODE, HonkRuntimeMode.serializer())

    /**
     * Publishes [mode]; a [target] also pins Global to that group or node in the same write, and null keeps the pin.
     * Returns what honk now runs. A 409 means honk's lifecycle refused it: read the mode again.
     */
    fun setMode(mode: Mode, target: HonkModePin? = null): HonkRuntimeMode =
        api.read("PUT", MODE, HonkRuntimeMode.serializer(), nativeJson.encodeToString(SetModeDto.serializer(), SetModeDto(mode.name.lowercase(), target)))

    companion object {
        /** The longest window honk's traffic history serves (`resources.traffic_history.max_window_seconds`). */
        const val HISTORY_SECONDS = 3_600

        /** The most samples one history read returns; a longer window comes thinned to these. */
        const val MAX_POINTS = 600

        private const val MODE = "/api/v1/x-honk/runtime/mode"
    }
}

/**
 * The traffic honk sees now: each way's rate over its last sample and the bytes since its counters started at
 * [sinceEpochMs]. Each figure is null until honk has a reading for it.
 */
internal data class RuntimeTraffic(
    val sinceEpochMs: Long?,
    val upRate: ULong?,
    val downRate: ULong?,
    val upTotal: ULong?,
    val downTotal: ULong?,
)

/**
 * Actual sample times in the window ending at [observedAt], oldest first. Missing rates remain null. [peakUp] and
 * [peakDown] are the highest rates over the whole window, before honk thinned it; null while it measured none.
 */
internal data class TrafficHistory(
    val observedAt: Long,
    val sampledAt: List<Long>,
    val up: List<ULong?>,
    val down: List<ULong?>,
    val peakUp: ULong? = null,
    val peakDown: ULong? = null,
)

/** An outbound's bytes since honk's counters started: [name] is a group's or node's name, or `direct` or `block`. */
internal data class OutboundTraffic(val name: String, val kind: OutboundKind, val up: ULong, val down: ULong) {
    val total = up.wide() + down.wide()
}

internal fun ULong.wide() = java.math.BigInteger(toString())

internal enum class OutboundKind { Group, Node, Builtin }

@Serializable
internal class RuntimeDto(val traffic: TrafficSummaryDto, val mode: String? = null)

/** `GET /x-honk/runtime/mode`: [mode] is `rule`, `direct` or `global` ([engineMode] null for any other); [target] the group or node Global is pinned to; [revision] counts honk's changes of mode since its start, an applied configuration's included. */
@Serializable
internal class HonkRuntimeMode(val mode: String, val writable: Boolean, val target: HonkModeTarget?, val revision: Long = 0) {
    val engineMode: Mode? get() = Mode.entries.firstOrNull { it.name.equals(mode, ignoreCase = true) }
}

/** [kind] is `group` or `node`; [available] is false when the active configuration no longer has it. */
@Serializable
internal class HonkModeTarget(val kind: String, val id: String, val name: String, val available: Boolean)

/** The group or node a Global pick pins: [kind] is `group` or `node`. */
@Serializable
internal data class HonkModePin(val kind: String, val id: String)

@Serializable
private class SetModeDto(val mode: String, val target: HonkModePin?)

/** `GET /x-honk/runtime/usage`: bytes per UTC hour or per local day, oldest first. */
@Serializable
internal data class HonkUsage(val buckets: List<HonkUsageBucket>)

/** [date] is the local day of a `day` bucket, null for an hour; [connections] counts those opened, empty ones too. */
@Serializable
internal data class HonkUsageBucket(
    @SerialName("bucket_start") val bucketStart: String,
    val date: String?,
    @SerialName("upload_bytes") val uploadBytes: String,
    @SerialName("download_bytes") val downloadBytes: String,
    @Serializable(with = DecimalCount::class) val connections: Long,
)

/** `GET /x-honk/dns/stats`: honk's DNS counters by name since [counterSince], such as `cache_hit` or `outcome_nxdomain`. */
@Serializable
internal class HonkDnsStats(
    @SerialName("observed_at") val observedAt: String,
    @SerialName("counter_since") val counterSince: String,
    val counters: Map<
        String,
        @Serializable(with = DecimalCount::class)
        Long,
        >,
)

/** honk's unsigned 64-bit decimal text as a [Long], [Long.MAX_VALUE] for one past it. */
internal object DecimalCount : KSerializer<Long> {
    override val descriptor = PrimitiveSerialDescriptor("dev.doona.android.honk.DecimalCount", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): Long = decoder.decodeString().toULong().coerceAtMost(Long.MAX_VALUE.toULong()).toLong()

    override fun serialize(encoder: Encoder, value: Long) = encoder.encodeString(value.toString())
}

/** honk sends 64-bit counts as decimal strings, each null while it has none. */
@Serializable
internal class TrafficSummaryDto(
    @SerialName("counter_since") val counterSince: String?,
    val bytes: TrafficBytesDto,
    val rates: TrafficRatesDto?,
) {
    fun toTraffic() = RuntimeTraffic(
        sinceEpochMs = counterSince?.let(::epochMs),
        upRate = rates?.upload?.toULong(),
        downRate = rates?.download?.toULong(),
        upTotal = bytes.upload?.toULong(),
        downTotal = bytes.download?.toULong(),
    )
}

@Serializable
internal class TrafficBytesDto(val upload: String?, val download: String?)

@Serializable
internal class TrafficRatesDto(
    @SerialName("upload_bytes_per_second") val upload: String?,
    @SerialName("download_bytes_per_second") val download: String?,
)

@Serializable
internal class TrafficHistoryDto(
    @SerialName("observed_at") val observedAt: String,
    val samples: List<TrafficSampleDto>,
    /** The highest rates in the window before honk thinned its samples; null while it observed none. */
    @SerialName("peak_upload_bytes_per_second") val peakUpload: String? = null,
    @SerialName("peak_download_bytes_per_second") val peakDownload: String? = null,
) {
    fun toHistory() = TrafficHistory(
        observedAt = epochMs(observedAt),
        sampledAt = samples.map { epochMs(it.sampledAt) },
        up = samples.map { it.upload?.toULong() },
        down = samples.map { it.download?.toULong() },
        peakUp = peakUpload?.toULong(),
        peakDown = peakDownload?.toULong(),
    )
}

@Serializable
internal class TrafficSampleDto(
    @SerialName("sampled_at") val sampledAt: String,
    @SerialName("upload_bytes_per_second") val upload: String?,
    @SerialName("download_bytes_per_second") val download: String?,
)

@Serializable
internal class OutboundsDto(val outbounds: List<OutboundDto>)

@Serializable
internal class OutboundDto(
    val name: String,
    val kind: String,
    @SerialName("upload_bytes") val upload: String,
    @SerialName("download_bytes") val download: String,
) {
    fun toOutbound() = OutboundTraffic(
        name = name,
        kind = checkNotNull(OUTBOUND_KINDS[kind]) { "outbound kind $kind" },
        up = upload.toULong(),
        down = download.toULong(),
    )
}

private val OUTBOUND_KINDS = mapOf("group" to OutboundKind.Group, "node" to OutboundKind.Node, "builtin" to OutboundKind.Builtin)

/** honk's RFC 3339 [timestamp] in epoch milliseconds. */
internal fun epochMs(timestamp: String): Long = OffsetDateTime.parse(timestamp).toInstant().toEpochMilli()
