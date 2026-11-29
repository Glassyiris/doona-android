package dev.doona.android.app

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.rvSystemScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * A step key on the app's page host: a page of its own on the stack that works on the ViewModels of the page it is a
 * step of, so a pick lands in that page's draft; popping the step clears nothing, a cancelled back keeps it and the draft.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RvNavStepTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var stack: MutableList<NavKey>
    private lateinit var back: OnBackPressedDispatcher
    private val cleared = mutableListOf<String>()

    /** The draft each page found among its ViewModels, by the page's name. */
    private val drafts = mutableMapOf<String, Draft>()

    private fun start(vararg keys: NavKey) {
        compose.setContent {
            RvTheme(rvSystemScheme(false), false) {
                val backStack = rememberNavBackStack(*keys)
                stack = backStack
                back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
                RvNavHost(backStack, Modifier.fillMaxSize()) {
                    entry<ActivityKey> { BasicText("activity") }
                    entry<PoliciesKey> { BasicText("policies") }
                    entry<GroupEditKey> { key -> DraftPage("edit ${key.groupId}") }
                    entry<GroupMembersKey> { key -> DraftPage("members ${key.groupId}") }
                }
            }
        }
        compose.waitForIdle()
    }

    /** A page showing [name] and the text of the draft among its ViewModels, which records when it is cleared. */
    @Composable
    private fun DraftPage(name: String) {
        val draft = viewModel { Draft(name, cleared) }
        drafts[name] = draft
        BasicText("$name: ${draft.text}")
    }

    private fun onUi(block: () -> Unit) {
        compose.runOnIdle(block)
        compose.waitForIdle()
    }

    private fun frames(n: Int) = repeat(n) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    @Test
    fun aStepWorksOnItsParentsDraftWhichOnlyThePopOfTheParentClears() {
        start(ActivityKey, PoliciesKey, GroupEditKey("g"))
        onUi { stack.push(GroupMembersKey("g")) }
        assertSame("the step finds the editor's draft", drafts.getValue("edit g"), drafts.getValue("members g"))
        onUi { drafts.getValue("members g").text = "picked" }
        onUi { back.onBackPressed() }

        assertEquals(listOf(ActivityKey, PoliciesKey, GroupEditKey("g")), stack.toList())
        assertEquals("back on the editor, with what the step picked", 1, shown("edit g: picked"))
        assertTrue("popping the step cleared nothing", cleared.isEmpty())
        onUi { back.onBackPressed() }
        assertEquals("the editor's pop clears its draft once", listOf("edit g"), cleared)
    }

    @Test
    fun aCancelledPredictiveBackKeepsTheStepAndTheDraft() {
        start(ActivityKey, PoliciesKey, GroupEditKey("g"), GroupMembersKey("g"))
        onUi { drafts.getValue("members g").text = "picked" }
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            back.dispatchOnBackStarted(BackEventCompat(EDGE_X, EDGE_Y, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(EDGE_X * 2, EDGE_Y, HALF, BackEventCompat.EDGE_LEFT))
        }
        frames(PIPELINE_FRAMES + 2)
        assertEquals("the editor under shows while the finger is down", 1, shown("edit g: picked"))
        compose.runOnIdle { back.dispatchOnBackCancelled() }
        frames(SETTLE_FRAMES)

        assertEquals(listOf(ActivityKey, PoliciesKey, GroupEditKey("g"), GroupMembersKey("g")), stack.toList())
        assertEquals("the step is back with its draft", 1, shown("members g: picked"))
        assertEquals(0, shown("edit g"))
        assertTrue(cleared.isEmpty())
    }
}

/** A page's draft, [text], recording the [owner] page that made it in [cleared] when Navigation 3 clears it. */
private class Draft(val owner: String, private val cleared: MutableList<String>) : ViewModel() {
    var text by mutableStateOf("")

    override fun onCleared() {
        cleared += owner
    }
}

// Frames before a move starts, and enough for any move to end; a swipe from the left edge, half way.
private const val PIPELINE_FRAMES = 3
private const val SETTLE_FRAMES = 30
private const val EDGE_X = 4f
private const val EDGE_Y = 800f
private const val HALF = 0.5f
