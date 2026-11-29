package dev.doona.android.feature.traffic

import dev.doona.android.engine.Status
import dev.doona.android.honk.HonkExamples
import dev.doona.android.honk.HonkFake
import dev.doona.android.honk.NativeRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.time.Instant

/** [TrafficViewModel.ui]: 流量詳情 from honk's `/runtime` and `/runtime/traffic/history`, read once a second. */
@OptIn(ExperimentalCoroutinesApi::class)
class TrafficViewModelTest {
    private val honk = HonkFake()
    private val status = MutableStateFlow<Status>(Status.Running(NOW - 5_000))

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.shown(): TrafficViewModel {
        val model = TrafficViewModel(NativeRuntime(honk), { NOW }, status, io = StandardTestDispatcher(testScheduler))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { model.ui.collect {} }
        runCurrent()
        return model
    }

    @Test
    fun thePageShowsHonksRatesSessionAndSamples() = runTest {
        honk.get(HonkExamples.RUNTIME_PATH, HonkExamples.RUNTIME)
        honk.get(HonkExamples.HISTORY_PATH, HonkExamples.HISTORY)
        val state = shown().ui.value
        assertEquals(32_768uL, state.downRate)
        assertEquals(4_096uL, state.upRate)
        assertEquals(listOf(16_384f, 32_768f), state.chart!!.down.filter { it.isFinite() })
        assertEquals(Instant.parse("2026-08-15T10:00:00Z").toEpochMilli(), state.chart.sampledAt.last())
        val session = state.session!!
        assertEquals(987_654_321uL, session.downTotal)
        assertEquals("since counter_since", (NOW - Instant.parse("2026-08-15T08:00:00Z").toEpochMilli()) / 1_000, session.seconds)
        assertEquals(32_768uL, session.peakDown)
    }

    @Test
    fun itReadsAgainEachSecondAndNotAfterThePageLeaves() = runTest {
        honk.get(HonkExamples.RUNTIME_PATH, HonkExamples.RUNTIME)
        honk.get(HonkExamples.HISTORY_PATH, HonkExamples.HISTORY)
        shown()
        val first = honk.calls.size
        advanceTimeBy(TrafficViewModel.TICK_MS)
        runCurrent()
        assertEquals("one more load", first * 2, honk.calls.size)
    }

    @Test
    fun aRangeReadsHonksSamplesOfItsWholeWindowAtOnce() = runTest {
        honk.get(HonkExamples.RUNTIME_PATH, HonkExamples.RUNTIME)
        honk.get(HonkExamples.HISTORY_PATH, HonkExamples.HISTORY)
        honk.get(HonkExamples.HOUR_HISTORY_PATH, HonkExamples.HISTORY)
        val model = shown()
        model.onRange(3)
        runCurrent()
        assertEquals(3, model.ui.value.chart?.range)
        assertEquals(HonkExamples.HOUR_HISTORY_PATH, honk.calls.last { "/history" in it.path }.path)
    }

    @Test
    fun aFailedSampleReadKeepsTheLastChart() = runTest {
        honk.get(HonkExamples.RUNTIME_PATH, HonkExamples.RUNTIME)
        honk.get(HonkExamples.HISTORY_PATH, HonkExamples.HISTORY)
        honk.on("GET", HonkExamples.HISTORY_PATH, 503, HonkExamples.UNAVAILABLE)
        val model = shown()
        val chart = model.ui.value.chart
        advanceTimeBy(TrafficViewModel.TICK_MS)
        runCurrent()
        assertEquals(chart, model.ui.value.chart)
    }

    @Test
    fun returningToTheSameTunnelKeepsItsChartWhenHistoryFails() = runTest {
        honk.get(HonkExamples.RUNTIME_PATH, HonkExamples.RUNTIME)
        honk.get(HonkExamples.HISTORY_PATH, HonkExamples.HISTORY)
        val model = TrafficViewModel(NativeRuntime(honk), { NOW }, status, io = StandardTestDispatcher(testScheduler))
        val collector = backgroundScope.launch { model.ui.collect {} }
        runCurrent()
        val chart = checkNotNull(model.ui.value.chart)
        val state = model.ui.value
        collector.cancel()
        advanceTimeBy(6_000)
        honk.on("GET", HonkExamples.HISTORY_PATH, 503, HonkExamples.UNAVAILABLE)
        backgroundScope.launch { model.ui.collect {} }
        assertEquals(state, model.ui.value)
        runCurrent()
        assertEquals(chart, model.ui.value.chart)
    }

    @Test
    fun disconnectAndReconnectDoNotKeepThePreviousChart() = runTest {
        honk.get(HonkExamples.RUNTIME_PATH, HonkExamples.RUNTIME)
        honk.get(HonkExamples.HISTORY_PATH, HonkExamples.HISTORY)
        honk.on("GET", HonkExamples.HISTORY_PATH, 503, HonkExamples.UNAVAILABLE)
        val model = shown()
        assertEquals(listOf(16_384f, 32_768f), model.ui.value.chart?.down?.filter { it.isFinite() })

        status.value = Status.Stopped
        runCurrent()
        assertNull(model.ui.value.chart)

        status.value = Status.Running(NOW)
        runCurrent()
        assertNull(model.ui.value.chart)
    }

    @Test
    fun ratesAndHistoryAcceptTheEntireUnsignedRange() = runTest {
        val max = ULong.MAX_VALUE.toString()
        val half = "9223372036854775808"
        honk.get(HonkExamples.RUNTIME_PATH, HonkExamples.RUNTIME.replace("\"32768\"", "\"$max\"").replace("\"4096\"", "null").replace("\"987654321\"", "\"$half\""))
        honk.get(HonkExamples.HISTORY_PATH, HonkExamples.HISTORY.replace("\"32768\"", "\"$half\"").replace("\"4096\"", "\"$max\"").replace("\"8192\"", "\"$max\""))
        val state = shown().ui.value
        assertEquals(ULong.MAX_VALUE, state.downRate)
        assertNull(state.upRate)
        assertEquals(half.toULong(), state.session!!.downTotal)
        assertEquals(half.toULong(), state.session.peakDown)
        assertEquals(ULong.MAX_VALUE, state.session.peakUp)
    }

    @Test
    fun withHonkUnreachableThePageHasNoFigures() = runTest {
        honk.on("GET", HonkExamples.RUNTIME_PATH, 503, HonkExamples.UNAVAILABLE)
        honk.on("GET", HonkExamples.HISTORY_PATH, 503, HonkExamples.UNAVAILABLE)
        val state = shown().ui.value
        assertNull(state.chart)
        assertNull(state.session)
        assertNull(state.downRate)
    }

    private companion object {
        val NOW = Instant.parse("2026-08-15T10:00:05Z").toEpochMilli()
    }
}
