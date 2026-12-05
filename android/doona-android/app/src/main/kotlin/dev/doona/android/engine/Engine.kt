package dev.doona.android.engine

import kotlinx.coroutines.flow.StateFlow

/**
 * The UI's only view of the VPN engine: the tunnel's state and the settings doona keeps itself. Everything honk holds,
 * subscriptions, nodes, groups and rules, the pages read through honk's native API. The service-backed implementation
 * lives in `vpn/`; FakeEngine (app/src/fake, built into debug and the unit tests only) serves previews and screenshot
 * tests. Every flow holds a complete snapshot: a change replaces the whole value.
 */
interface Engine {
    /** False until honk has opened, or failed to: until then its answers do not say what the user saved. */
    val ready: StateFlow<Boolean>
    val status: StateFlow<Status>

    /** honk's rates while the tunnel runs and this is collected; null while honk has none to give. */
    val traffic: StateFlow<Traffic?>
    val settings: StateFlow<Settings>

    /**
     * False until the stored per-app policy has been read, or found unreadable: until then `settings.perApp` is the
     * default, not what the user saved, and an edit that starts from it would overwrite the saved policy.
     */
    val perAppLoaded: StateFlow<Boolean>

    /**
     * The default network with internet capability as Android reports it to doona, which stays outside its own tunnel;
     * offline when there is none. It does not depend on the tunnel's status, and its value is current without a collector.
     */
    val network: StateFlow<NetworkState>

    /** Starts the tunnel. The caller has already obtained VPN consent: `VpnService.prepare` returned null. */
    fun connect()

    fun disconnect()

    /**
     * Stores [perApp] and applies it: a running tunnel is rebuilt, which drops open connections, and the call returns
     * once the rebuilt tunnel is up or failed. The policy is committed whatever the caller does meanwhile. Fails with
     * an [EngineException] when it could not be stored, and with a [RebuildFailedException] when it was stored but the
     * tunnel could not be rebuilt with it.
     */
    suspend fun setPerApp(perApp: PerApp): Result<Unit>
}

/**
 * Codes shared with the core (`plans/v1/core-api.md`). Raw details never reach the UI: they may hold subscription URLs.
 * [LocalNetwork]: the failed connection or download went to an address on the local network, which Android 17 lets doona
 * reach only with the `ACCESS_LOCAL_NETWORK` permission (ARCH D26). [StorageFull], [WriteFailed]: `state.json` was not
 * written, as the disk or the app's quota is full, or for another I/O error. [Unconfirmed]: a write honk may have
 * taken although it failed, so it is read again before it is sent again. [PublicationDegraded]: honk published a
 * provider's new nodes but runs degraded. honk's own refusals: [InUse], a node a group or proxy chain still uses;
 * [SecretInContent], submitted text that holds honk's listener secret; [ListTooLarge], a node or provider list too large
 * for honk to send at all; [ReadFailed], a read honk could not take now, with no change in progress.
 */
enum class ErrorCode {
    Unsupported,
    DuplicateProviderName,
    InvalidArgument,
    NotFound,
    FetchFailed,
    TooLarge,
    RequestTooLarge,
    ParseFailed,
    NoNodes,
    Busy,
    Internal,
    ProbeIncomplete,
    LocalNetwork,
    DnsFailed,
    StorageFull,
    WriteFailed,
    Conflict,
    SourceLimit,
    NonNativeSource,
    ActivationFailed,
    Unconfirmed,
    PublicationDegraded,
    PublicationRejected,
    InUse,
    SecretInContent,
    ListTooLarge,
    ReadFailed,
}

/** [users]: for [ErrorCode.InUse], the IDs of the groups and proxy chains honk named as still using the node. */
class EngineException(val code: ErrorCode, val users: List<String> = emptyList()) : Exception(code.name)

/**
 * A policy that was stored, but the tunnel rebuilt with it failed to start for [reason], with the core's [code] when it
 * gave one; the tunnel is [Status.Failed] with both.
 */
class RebuildFailedException(val reason: FailureReason, val code: ErrorCode? = null) : Exception(reason.name)

sealed interface Status {
    data object Stopped : Status

    data object Starting : Status

    data class Running(val sinceEpochMs: Long) : Status

    data object Stopping : Status

    /** [code] is the core's own answer when it refused the start, such as [ErrorCode.NoNodes]; null for any other failure. */
    data class Failed(val reason: FailureReason, val code: ErrorCode? = null) : Status
}

enum class FailureReason {
    /** `OnlyListed` resolved to no installed app; connecting would capture doona itself. */
    NoAllowedApps,

    /** The tunnel or honk did not start. */
    StartFailed,

    /** honk's data path stopped on its own after starting. */
    CoreStopped,

    /** Android revoked VPN authorization, for example when another VPN took over. */
    Revoked,

    /** The tunnel does not support Android's lockdown mode. */
    LockdownEnabled,

    /** Android did not provide a tunnel descriptor. */
    VpnNotEstablished,
}

/** honk's rates over its last sample, in bytes per second. */
data class Traffic(val upRate: Long, val downRate: Long)

/**
 * Global sends every flow through the main group and Direct sends every flow straight out. Rule sends each new flow
 * where the first rule that matches it says, and a flow no rule matched through the main group.
 */
enum class Mode { Global, Direct, Rule }

enum class Network { Tcp, Udp }

enum class GroupKind(val manual: Boolean) { Selector(true), UrlTest(false), LoadBalance(false), Fallback(false), Score(false) }

/**
 * A node or a nested group. [id] stays the same across subscription refreshes; [name] is only for display and may
 * repeat. [latencyMs] is null before the first probe and after a failed one; [failed] tells them apart, and [error] says
 * why the probe failed when known: [ErrorCode.DnsFailed] for DNS or [ErrorCode.LocalNetwork] for a local dial.
 */
data class Member(
    val id: String,
    val name: String,
    val latencyMs: Int? = null,
    val failed: Boolean = false,
    val isGroup: Boolean = false,
    /** The source subscription; null for static nodes and groups. */
    val subscriptionId: String? = null,
    val error: ErrorCode? = null,
    /**
     * The country or region the core reads from the node's name, as an ISO 3166 code (`JP`, `HK`): a display hint, not
     * where the server is; null when the name gives none, and for groups.
     */
    val region: String? = null,
)

/** Like the core catalog, [selectedId] and [pinned] report the TCP selection even when the networks differ. */
data class Group(
    /** `g-` plus the group's name; stable. */
    val id: String,
    val name: String,
    val kind: GroupKind,
    val members: List<Member>,
    val tcp: Selection,
    val udp: Selection = tcp,
    val testing: Boolean = false,
) {
    constructor(
        id: String,
        name: String,
        kind: GroupKind,
        members: List<Member>,
        selectedId: String?,
        pinned: Boolean = false,
        testing: Boolean = false,
    ) : this(id, name, kind, members, Selection(selectedId, pinned), testing = testing)

    data class Selection(val selectedId: String?, val pinned: Boolean)

    val selectedId: String? get() = tcp.selectedId
    val pinned: Boolean get() = tcp.pinned

    /** Whether the selected members differ, regardless of which network is pinned. */
    val networksDiffer: Boolean get() = tcp.selectedId != udp.selectedId
}

/**
 * One revision of the core's catalog. [mainGroupId] is the group [Mode.Global] sends every flow through, and [Mode.Rule]
 * each flow no rule matched; [ruleSource] is where Rule's rules come from, present in every mode.
 */
data class Catalog(
    val mode: Mode,
    val groups: List<Group>,
    val subscriptions: List<Subscription>,
    val mainGroupId: String,
    val ruleSource: RuleSource,
)

/** Access [uri] only to share it. Formatting the value or its enclosing Result must not expose credentials. */
@JvmInline
value class ShareLink(val uri: String) {
    override fun toString(): String = "ShareLink([redacted])"
}

enum class SubscriptionFormat { ShareLinks, Base64, Sip008, Clash, SingBox }

/**
 * Quota fields come from the provider's `subscription-userinfo` header and stay null when it sends none. [lastFetch] is
 * null while the core has never fetched it, as for a subscription a hand-written `.dae` declares. [userAgent] is the
 * User-Agent its fetches send, null for the core's default; keep it out of logs and exports, as the URL.
 */
data class Subscription(
    val id: String,
    val name: String,
    val url: String,
    val nodes: Int,
    val lastFetch: SubscriptionFetch?,
    val error: ErrorCode? = null,
    val usedBytes: Long? = null,
    val totalBytes: Long? = null,
    val expiresAtEpochMs: Long? = null,
    val userAgent: String? = null,
)

/** A subscription's last successful fetch: when it ended, and how the body was written. */
data class SubscriptionFetch(val atEpochMs: Long, val format: SubscriptionFormat)

/** Which apps use the tunnel. doona itself never does: its own sockets go out directly. */
data class PerApp(val policy: AppPolicy = AppPolicy.All, val packages: Set<String> = emptySet())

enum class AppPolicy { All, OnlyListed, ExceptListed }

data class Settings(
    val perApp: PerApp = PerApp(),
    /**
     * Whether Android blocks traffic outside this VPN. False when the VPN service is not running;
     * while connecting or reconnecting it keeps the last reading taken while running.
     */
    val lockdownEnabled: Boolean = false,
)
