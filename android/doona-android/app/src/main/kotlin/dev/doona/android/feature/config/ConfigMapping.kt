package dev.doona.android.feature.config

import dev.doona.android.feature.policies.HonkPolicyRead
import dev.doona.android.feature.policies.honkUpstreams
import dev.doona.android.honk.HonkConfig
import dev.doona.android.honk.HonkDnsRules
import dev.doona.android.honk.HonkRevision
import java.time.Instant

/** The text of the UTF-8 bytes `[start, end)` of [text]. */
internal fun rvSpanText(text: String, start: Int, end: Int): String = text.encodeToByteArray().decodeToString(start, end)

/**
 * honk's files as the pages list them: the entry, then the includes in load order. honk does not say which file names
 * an include, so each sits under the entry.
 */
internal fun rvConfigFiles(config: HonkConfig): List<RvConfigFile> {
    val entry = config.main
    // honk-gap:config-entry
    return config.files.map { RvConfigFile(it.path, if (it === entry) null else entry.path, it.lineCount) }
}

/**
 * The overview of honk's accepted [config], loaded when its entry was: its files, what honk runs ([policies], the DNS
 * servers of the files, the DNS rules [dns]), and the omissions honk explicitly reports.
 */
internal fun rvConfigState(config: HonkConfig, policies: HonkPolicyRead, dns: HonkDnsRules, nowEpochMs: Long): RvConfigState = RvConfigState(
    rev = config.revision,
    appliedAtEpochMs = Instant.parse(config.main.loadedAt).toEpochMilli(),
    files = rvConfigFiles(config),
    summary = RvConfigSummary(
        subscriptions = policies.subscriptions.size,
        nodes = policies.nodes.size,
        groups = policies.groups.size,
        trafficRules = policies.rules.rules.count { !it.isFallback },
        dnsUpstreams = honkUpstreams(config).size,
        dnsRequestRules = dns.request.size,
        dnsResponseRules = dns.response.size,
    ),
    skipped = config.files.let { files ->
        config.diagnostics.mapNotNull { diagnostic ->
            val reason = when (diagnostic.code) {
                "unsupported-dns-condition" -> RvSkipReason.DnsCondition
                "invalid-dns-rule", "invalid-dns-network", "incomplete-dns-rule", "invalid-qtype", "trailing-matcher-text" -> RvSkipReason.InvalidDnsRule
                else -> return@mapNotNull null
            }
            val source = files.firstOrNull { it.id == diagnostic.sourceId }
            val line = diagnostic.line?.takeIf { source != null && it in 1L..source.lineCount.toLong() }?.toInt()
            val text = line?.let { source?.content?.splitToSequence("\r\n", "\n")?.elementAtOrNull(it - 1) }
            RvSkipped(text.orEmpty(), source?.path?.takeIf { text != null }, line?.takeIf { text != null }, listOf(reason))
        }
    },
    nowEpochMs = nowEpochMs,
)

/** A revision of honk's configuration db: `import`, `activate` (a restore) or `write` (an edit); honk keeps no names. */
internal fun rvRevision(revision: HonkRevision): RvRevision = RvRevision(
    rev = revision.revision.toInt(),
    appliedAtEpochMs = Instant.parse(revision.createdAt).toEpochMilli(),
    origin = when (revision.origin) {
        "import" -> RvRevisionOrigin.Import
        "activate" -> RvRevisionOrigin.Restore
        else -> RvRevisionOrigin.Edit
    },
)
