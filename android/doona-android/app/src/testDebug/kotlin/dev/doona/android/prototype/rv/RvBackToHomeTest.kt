package dev.doona.android.prototype.rv

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.testing.Seed
import dev.doona.android.testing.seedColorScheme
import dev.doona.android.testing.setDoonaContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** Back from a tab home in the sample's host: 活動 exits, every other tab goes to 活動, and a stacked page pops first. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RvBackToHomeTest {
    @get:Rule
    val compose = createComposeRule()

    private var stack by mutableStateOf(listOf("activity"))
    private lateinit var dispatcher: OnBackPressedDispatcher

    private fun host(start: List<String>) {
        stack = start
        compose.setDoonaContent {
            RvTheme(seedColorScheme(Seed.Cyan.argb, false), false) {
                dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
                RvStackHost(stack, onBack = { stack = stack.dropLast(1) }, onTab = { stack = listOf(it) }) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun aTabOtherThanActivityGoesToActivity() {
        host(listOf("policy"))
        listOf("policy", "connections", "settings").forEach { tab ->
            compose.runOnIdle { stack = listOf(tab) }
            compose.waitForIdle()
            assertTrue("$tab handles back", dispatcher.hasEnabledCallbacks())
            compose.runOnIdle { dispatcher.onBackPressed() }
            compose.waitForIdle()
            assertEquals("$tab goes to activity", listOf("activity"), stack)
            assertFalse("activity leaves back to the system", dispatcher.hasEnabledCallbacks())
        }
    }

    @Test
    fun activityLeavesBackToTheSystem() {
        host(listOf("activity"))
        assertFalse(dispatcher.hasEnabledCallbacks())
        assertEquals(listOf("activity"), stack)
    }

    @Test
    fun aPageStackedOnATabPopsFirst() {
        host(listOf("settings", "theme"))
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(listOf("settings"), stack)
    }
}
