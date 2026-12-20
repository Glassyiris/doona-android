package dev.doona.android.vpn

import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.PerApp
import kotlinx.coroutines.CancellationException

/**
 * Resolved per-app routing policy passed to honk's hot `replaceAppRoutingPolicy` without rebuilding Android's TUN.
 * Self-exclusion stays permanently on `VpnService.Builder.addDisallowedApplication(packageName)`.
 */
internal data class ResolvedAppPolicy(val mode: Int, val uids: IntArray, val unknownDirect: Boolean) {
    override fun equals(other: Any?) =
        other is ResolvedAppPolicy && mode == other.mode && unknownDirect == other.unknownDirect && uids.contentEquals(other.uids)

    override fun hashCode() = 31 * (31 * mode + unknownDirect.hashCode()) + uids.contentHashCode()

    companion object {
        const val MODE_NONE = 0
        const val MODE_BYPASS_LISTED = 1
        const val MODE_PROXY_ONLY_LISTED = 2

        /**
         * Resolves [perApp] against [uidOf] (never listing [selfPackage]). Under Always-On [lockdown], Android
         * forbids bypassing the VPN, so [MODE_NONE] is forced. Returns null when [AppPolicy.OnlyListed] leaves zero
         * installed apps (fail-closed: `NoAllowedApps`).
         */
        fun resolve(perApp: PerApp, selfPackage: String, lockdown: Boolean, uidOf: (String) -> Int?): ResolvedAppPolicy? {
            if (lockdown || perApp.policy == AppPolicy.All) {
                return ResolvedAppPolicy(MODE_NONE, IntArray(0), unknownDirect = false)
            }
            val uids = (perApp.packages - selfPackage).mapNotNullTo(sortedSetOf(), uidOf).toIntArray()
            return when (perApp.policy) {
                AppPolicy.ExceptListed -> ResolvedAppPolicy(MODE_BYPASS_LISTED, uids, unknownDirect = false)
                AppPolicy.OnlyListed -> uids.takeIf { it.isNotEmpty() }?.let { ResolvedAppPolicy(MODE_PROXY_ONLY_LISTED, it, unknownDirect = true) }
                AppPolicy.All -> ResolvedAppPolicy(MODE_NONE, IntArray(0), unknownDirect = false)
            }
        }
    }
}

/** Resolves and hot-swaps [perApp] onto [core]; returns null on success or the failure reason. */
internal suspend fun pushAppRoutingPolicy(
    core: HonkCore,
    opener: CoreOpener,
    host: TunHost,
    perApp: suspend () -> PerApp,
): FailureReason? {
    val policy = try {
        ResolvedAppPolicy.resolve(perApp(), host.selfPackage, host.isLockdown, host::packageUid)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return FailureReason.StartFailed
    } ?: return FailureReason.NoAllowedApps
    return try {
        core.replaceAppRoutingPolicy(policy.mode, policy.uids, policy.unknownDirect)
        null
    } catch (e: CancellationException) {
        throw e
    } catch (_: LinkageError) {
        opener.disable()
        FailureReason.IncompatibleCore
    } catch (e: Exception) {
        VpnLog.warn("replaceAppRoutingPolicy failed: ${e.javaClass.simpleName}")
        FailureReason.StartFailed
    }
}
