package dev.doona.android.engine

import kotlinx.coroutines.flow.StateFlow

/**
 * The UI's only view of the VPN engine: the tunnel's state and the settings doona keeps itself. Everything honk holds,
 * subscriptions, nodes, groups and rules, the pages read through honk's native API. The service-backed implementation
 * lives in `vpn/`; FakeEngine (app/src/fake, built into debug and the unit tests only) serves previews and screenshot
 * tests. Every flow holds a complete snapshot: a change replaces the whole value.
 */
interface Engine {
    /**
     * False until honk has opened, or failed to, and while it is in recovery until a restore takes it out: until then its
     * answers do not say what the user saved. Pages that read honk once read it again when this turns true.
     */
    val ready: StateFlow<Boolean>

    /** The mode honk actually opened with, or null before its first successful open. */
    val appliedPerformanceMode: StateFlow<Boolean?>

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
     * The best network with internet that is not a VPN, as Android ranks them; offline when there is none, even while a
     * VPN, doona's own included, stays connected with nothing under it. It does not depend on the tunnel's status, and
     * its value is current without a collector.
     */
    val network: StateFlow<NetworkState>

    /** Starts the tunnel. The caller has already obtained VPN consent: `VpnService.prepare` returned null. */
    fun connect()

    /** Retries the displayed rebuild on its original capture. Does not request VPN consent. */
    fun retryHeld(expected: Status.Failed)

    fun disconnect()

    /**
     * Stores [perApp] and applies it: a running or held tunnel is rebuilt, which drops open connections, and the call
     * returns once the rebuild settles. The policy is committed whatever the caller does meanwhile. Fails with an
     * [EngineException] when it could not be stored, and a [RebuildFailedException] when it was stored but the tunnel
     * could not be rebuilt with it. Without a replacement, the previous capture stays in place if still usable.
     */
    suspend fun setPerApp(perApp: PerApp): Result<Unit>

    /** Reads honk's state again after a page activated a revision, which can take it out of recovery. */
    fun revisionActivated() {}
}

/**
 * Codes shared with the core (`plans/v1/core-api.md`). Raw details never reach the UI: they may hold subscription URLs.
 * [LocalNetwork]: the failed connection or download went to an address on the local network, which Android 17 lets doona
 * reach only with the `ACCESS_LOCAL_NETWORK` permission (ARCH D26). [StorageFull], [WriteFailed]: `state.json` was not
 * written, as the disk or the app's quota is full, or for another I/O error. [Unconfirmed]: a write honk may have
 * taken although it failed, so it is read again before it is sent again. [PublicationDegraded]: honk published a
 * provider's new nodes but runs degraded. honk's own refusals: [InUse], a node a group or proxy chain still uses;
 * [SecretInContent], submitted text that holds honk's listener secret; [ListTooLarge], a node or provider list too large
 * for honk to send at all; [ReadFailed], a read honk could not take now, with no change in progress. [Offline]: doona's
 * own, for an action that needs the network while Android reports none. [TunSetting]: a configuration with a TUN option
 * honk cannot run inside Android's VPN. [Refused]: a change honk forbids (403) for a reason with no code of its own.
 */
enum class ErrorCode {
    Unsupported,
    DuplicateProviderName,
    DuplicateProviderUrl,
    FileExists,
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
    Offline,
    TunSetting,
    Refused,
    RateLimited,
}

/**
 * [users]: for [ErrorCode.InUse], the IDs of the groups and proxy chains honk named as still using the node.
 * [restartSetting]: for a configuration honk refused before writing because a changed setting cannot change while it runs, that setting's path; null otherwise.
 * [operationId]: for a refresh refused because one is running, the running operation, when honk names it.
 * [nativeMessage]: for a request honk refused as invalid (400 or 422), the message of its error, which says what is wrong with the input; null otherwise.
 */
class EngineException(
    val code: ErrorCode,
    val users: List<String> = emptyList(),
    val operationId: String? = null,
    val nativeCode: String? = null,
    val subscriptionFetch: SubscriptionFetchDetails? = null,
    val restartSetting: String? = null,
    val nativeMessage: String? = null,
) : Exception(code.name)

/** The policy was stored, but its rebuild failed. Retry belongs to the capture named by [failure]. */
class RebuildFailedException(val failure: Status.Failed) : Exception(failure.reason.name)

sealed interface Status {
    /** No capture or teardown remains for the caller to disconnect. */
    val ended: Boolean get() = this is Stopped || (this is Failed && !trafficHeld)

    data object Stopped : Status

    data object Starting : Status

    /** [rebuildFailure] belongs to the capture that stayed up when its replacement failed. */
    data class Running(val sinceEpochMs: Long, internal val rebuildFailure: Failed? = null) : Status

    data object Stopping : Status

    /**
     * [trafficHeld] means capture without forwarding; [routesCovered] excludes a missing NAT64 route.
     * [captureRequest] identifies the session across rebuilds so Retry cannot act on a different tunnel.
     */
    data class Failed(
        val reason: FailureReason,
        val code: ErrorCode? = null,
        val trafficHeld: Boolean = false,
        val routesCovered: Boolean = true,
        val captureRequest: Long = 0,
    ) : Status
}

internal val Status.trafficHeld: Boolean get() = this is Status.Failed && trafficHeld

internal val Status.vpnTrafficPaused: Boolean get() = this is Status.Failed && trafficHeld && routesCovered

enum class FailureReason {
    /** `OnlyListed` resolved to no installed app; connecting would capture doona itself. */
    NoAllowedApps,

    /** The tunnel or honk did not start. */
    StartFailed,

    /** The packaged library does not implement this app's JNI surface. */
    IncompatibleCore,

    /** honk's data path stopped on its own after starting. */
    CoreStopped,

    /** Android revoked VPN authorization, for example when another VPN took over. */
    Revoked,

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

/** Which apps use the tunnel. doona itself never does: its own sockets go out directly. */
data class PerApp(val policy: AppPolicy = AppPolicy.All, val packages: Set<String> = emptySet())

enum class AppPolicy { All, OnlyListed, ExceptListed }

data class Settings(val perApp: PerApp = PerApp())
