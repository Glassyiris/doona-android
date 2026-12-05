package dev.doona.android.engine.fake

import dev.doona.android.engine.Status
import dev.doona.android.engine.Traffic

/** The RV preview and benchmark engine: connected since the prototype's 10:24 UTC snapshot started. */
fun rvSampleEngine(): FakeEngine = FakeEngine(status = Status.Running(RV_SAMPLE_START), traffic = Traffic(upRate = 47_617, downRate = 1_981_209))

/** When the RV prototype's session started, in epoch milliseconds. */
const val RV_SAMPLE_START = 1_795_336_920_000L
