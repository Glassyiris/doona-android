package dev.doona.android.feature.policies

import dev.doona.android.engine.Mode
import dev.doona.android.feature.model.RvRouteMode
import org.junit.Assert.assertEquals
import org.junit.Test

class PolicyMappingTest {
    @Test
    fun `modes map both ways`() {
        assertEquals(listOf(RvRouteMode.Global, RvRouteMode.Direct, RvRouteMode.Rule), Mode.entries.map(::rvRouteMode))
        Mode.entries.forEach { assertEquals(it, engineMode(rvRouteMode(it))) }
    }
}
