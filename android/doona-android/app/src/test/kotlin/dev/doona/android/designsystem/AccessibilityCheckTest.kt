package dev.doona.android.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvGlyph
import dev.doona.android.designsystem.rv.RvRoundButton
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.testing.Seed
import dev.doona.android.testing.checkAccessibility
import dev.doona.android.testing.drawFully
import dev.doona.android.testing.seedColorScheme
import dev.doona.android.testing.setDoonaContent
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.doona.android.icons.R as IconsR

/**
 * The accessibility check of the screenshot tests must fail on what it is there for. An action with no name is the
 * defect it exists to catch: the check passes the labelled round button and fails the unlabelled one, and fails a bare
 * glyph that only clicks, which ATF alone passes (see [checkAccessibility]).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-w412dp-h915dp-notnight-xxhdpi")
class AccessibilityCheckTest {
    @get:Rule
    val compose = createComposeRule()

    private fun check(content: @Composable () -> Unit): Throwable? {
        compose.setDoonaContent { RvTheme(seedColorScheme(Seed.Cyan.argb, false), false) { content() } }
        compose.drawFully()
        return runCatching { compose.onRoot().checkAccessibility() }.exceptionOrNull()
    }

    private fun roundButton(label: String) = check { RvRoundButton(IconsR.drawable.sym_search, label, onClick = {}) }

    @Test
    fun aLabelledRoundButtonPasses() {
        val failure = roundButton("Search")
        assertNull(failure?.toString(), failure)
    }

    @Test
    fun anUnlabelledRoundButtonFails() = assertNotNull("the check passed a round button that a screen reader cannot name", roundButton(""))

    @Test
    fun aBareGlyphThatOnlyClicksFails() = assertNotNull(
        "the check passed a glyph that a screen reader cannot name",
        check { Box(Modifier.minimumInteractiveComponentSize().clickable {}) { RvGlyph(IconsR.drawable.sym_refresh, 24.dp, Rv.colors.text) } },
    )
}
