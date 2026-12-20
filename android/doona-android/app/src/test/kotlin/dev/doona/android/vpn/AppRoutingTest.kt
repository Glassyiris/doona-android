package dev.doona.android.vpn

import dev.doona.android.BuildConfig
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.PerApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppRoutingTest {
    private val uids = mapOf(
        "org.mozilla.firefox" to 10101,
        "com.example.chat" to 10102,
        SELF to 10099,
    )

    private fun resolve(policy: AppPolicy, lockdown: Boolean = false, vararg packages: String) =
        ResolvedAppPolicy.resolve(PerApp(policy, packages.toSet()), SELF, lockdown, uids::get)

    @Test
    fun allUsesModeNoneAndEmptyUids() {
        assertEquals(
            ResolvedAppPolicy(ResolvedAppPolicy.MODE_NONE, IntArray(0), unknownDirect = false),
            resolve(AppPolicy.All, false, "org.mozilla.firefox"),
        )
    }

    @Test
    fun exceptListedBypassesInstalledListedUidsAndExcludesSelf() {
        assertEquals(
            ResolvedAppPolicy(ResolvedAppPolicy.MODE_BYPASS_LISTED, intArrayOf(10101), unknownDirect = false),
            resolve(AppPolicy.ExceptListed, false, "org.mozilla.firefox", SELF, "gone.app"),
        )
    }

    @Test
    fun onlyListedProxiesOnlyInstalledListedUidsAndMarksUnknownDirect() {
        assertEquals(
            ResolvedAppPolicy(ResolvedAppPolicy.MODE_PROXY_ONLY_LISTED, intArrayOf(10102), unknownDirect = true),
            resolve(AppPolicy.OnlyListed, false, "com.example.chat", SELF, "gone.app"),
        )
    }

    @Test
    fun onlyListedWithNoInstalledAppIsRefusedFailClosed() {
        assertNull(resolve(AppPolicy.OnlyListed, false, "gone.app", SELF))
        assertNull(resolve(AppPolicy.OnlyListed, false))
    }

    @Test
    fun lockdownForcesModeNoneRegardlessOfSavedPerAppPolicy() {
        val none = ResolvedAppPolicy(ResolvedAppPolicy.MODE_NONE, IntArray(0), unknownDirect = false)
        assertEquals(none, resolve(AppPolicy.ExceptListed, lockdown = true, "org.mozilla.firefox"))
        assertEquals(none, resolve(AppPolicy.OnlyListed, lockdown = true, "com.example.chat"))
        assertEquals(none, resolve(AppPolicy.OnlyListed, lockdown = true, "gone.app"))
    }

    private companion object {
        const val SELF = BuildConfig.APPLICATION_ID
    }
}
