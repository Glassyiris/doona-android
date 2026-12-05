package dev.doona.android.engine.fake

import dev.doona.android.engine.Status

fun rvSampleEngine(): FakeEngine = FakeEngine(Status.Running(RvSampleTraffic.START), RvSampleTraffic.traffic)
