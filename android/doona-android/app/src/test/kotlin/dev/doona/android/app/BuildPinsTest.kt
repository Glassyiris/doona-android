package dev.doona.android.app

import dev.doona.android.engine.BuildInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class BuildPinsTest {
    @Test
    fun aboutUsesTheGeneratedCoreRevision() {
        assertEquals(BuildInfo.HONK_REVISION.substring(0, 7), HONK_REVISION)
    }
}
