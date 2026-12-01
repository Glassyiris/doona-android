package dev.doona.android.feature.localnetwork

import dev.doona.android.engine.ErrorCode
import dev.doona.android.engine.fake.FakeEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The tunnel's local network warning asks for the permission, and withdraws the question when it clears. */
@OptIn(ExperimentalCoroutinesApi::class)
class LocalNetworkWatchTest {
    private var granted = false
    private val access = LocalNetworkAccess { granted }

    /** Watches [fake] in the test's background, so the watch ends with the test. */
    private fun TestScope.watched(fake: FakeEngine) = watchLocalNetwork(fake, access, backgroundScope)

    @Test
    fun theTunnelsWarningAsksAndAYesNeedsNothingMore() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakeEngine()
        watched(fake)
        assertNull(access.prompt.value)
        fake.warning.value = ErrorCode.LocalNetwork
        assertEquals(LocalNetworkPrompt.Ask, access.prompt.value)
        access.requesting()
        granted = true
        access.answered(true)
        assertNull(access.prompt.value)
    }

    @Test
    fun aWarningThatClearsBeforeTheAnswerWithdrawsTheReason() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakeEngine()
        watched(fake)
        fake.warning.value = ErrorCode.LocalNetwork
        assertEquals(LocalNetworkPrompt.Ask, access.prompt.value)
        fake.warning.value = null
        assertNull(access.prompt.value)
        // Not a refusal: the next report asks again.
        fake.warning.value = ErrorCode.LocalNetwork
        assertEquals(LocalNetworkPrompt.Ask, access.prompt.value)
    }

    @Test
    fun aWarningAfterARefusalShowsTheWayToTheSettings() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakeEngine()
        watched(fake)
        fake.warning.value = ErrorCode.LocalNetwork
        assertEquals(LocalNetworkPrompt.Ask, access.prompt.value)
        access.declined()
        fake.warning.value = null
        fake.warning.value = ErrorCode.LocalNetwork
        assertEquals(LocalNetworkPrompt.Denied, access.prompt.value)
        // Disconnected before the user saw it: the refusal comes down too.
        fake.warning.value = null
        assertNull(access.prompt.value)
    }
}
