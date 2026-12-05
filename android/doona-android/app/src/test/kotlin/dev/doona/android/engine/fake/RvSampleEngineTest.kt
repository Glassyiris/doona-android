package dev.doona.android.engine.fake

import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RvSampleEngineTest {
    @Test
    fun previewRetainsItsRunningSnapshotAndAppliesPerAppPolicy() = runTest {
        val engine = rvSampleEngine()
        assertEquals(Status.Running(1_795_336_920_000), engine.status.value)
        assertEquals(1_981_209L, engine.traffic.value.downHistory.last())
        val policy = PerApp(AppPolicy.OnlyListed, setOf("app"))
        engine.setPerApp(policy).getOrThrow()
        engine.disconnect()
        assertEquals(Status.Stopped, engine.status.value)
        engine.connect()
        assertTrue(engine.status.value is Status.Running)
        assertEquals(policy, engine.settings.value.perApp)
    }
}
