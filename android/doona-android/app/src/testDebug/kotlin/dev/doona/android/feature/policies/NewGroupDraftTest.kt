package dev.doona.android.feature.policies

import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.app.ActivityKey
import dev.doona.android.app.GroupNewKey
import dev.doona.android.app.PoliciesKey
import dev.doona.android.app.RvNavHost
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.rvSystemScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/**
 * c-04: 新增群組's draft lives among 策略's ViewModels, so 新增群組 and its pickers change one draft; a process that dies
 * on 新增群組 brings the page back with the draft as it was, as the page's own saved state did before it moved there.
 */
@RunWith(AndroidJUnit4::class)
class NewGroupDraftTest {
    private var draft: NewGroupViewModel? = null

    private fun ActivityController<ComponentActivity>.host(): ActivityController<ComponentActivity> = apply {
        get().setContent {
            RvTheme(rvSystemScheme(false), false) {
                val backStack = rememberNavBackStack(ActivityKey, PoliciesKey, GroupNewKey)
                RvNavHost(backStack, Modifier.fillMaxSize()) {
                    entry<ActivityKey> { BasicText("activity") }
                    entry<PoliciesKey> { BasicText("policies") }
                    entry<GroupNewKey> {
                        draft = viewModel()
                        BasicText("new group")
                    }
                }
            }
        }
    }

    @Test
    fun aNewGroupsDraftSurvivesProcessDeath() {
        val first = Robolectric.buildActivity(ComponentActivity::class.java).create().host().start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        val before = checkNotNull(draft)
        before.name = "旅行"
        before.ids = listOf("a", "b")
        before.kind = "fallback"
        before.default = "a"
        before.final = "b"

        // The process dies on 新增群組: only the saved state survives.
        val state = Bundle()
        first.pause().saveInstanceState(state).stop().destroy()
        draft = null
        val second = Robolectric.buildActivity(ComponentActivity::class.java).create(state).host().start().restoreInstanceState(state).postCreate(state).resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        val after = checkNotNull(draft)
        assertNotSame("a new process makes the ViewModel again", before, after)
        assertEquals("旅行", after.name)
        assertEquals(listOf("a", "b"), after.ids)
        assertEquals("fallback", after.kind)
        assertEquals("a", after.default)
        assertEquals("b", after.final)
        second.close()
    }
}
