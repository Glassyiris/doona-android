package dev.doona.android.engine.fake

import dev.doona.android.engine.Traffic

/** The RV prototype's 10:24 UTC snapshot, including the exact minute plotted by its traffic chart. */
internal object RvSampleTraffic {
    const val START = 1_795_336_920_000L

    private val upMinute = listOf<Long>(
        6713, 7949, 8093, 8938, 8135, 8512, 7006, 142630, 53710, 7695,
        6803, 7438, 6400, 5097, 6058, 6367, 8118, 8406, 8183, 189017,
        154654, 198856, 169271, 143208, 154176, 201600, 134723, 183313, 171954, 136303,
        155771, 137226, 97253, 61059, 30672, 8446, 7971, 6513, 5923, 6253,
        5514, 7663, 133420, 49287, 9018, 9606, 8426, 9093, 9393, 397094,
        724639, 769078, 732297, 720069, 758079, 778716, 344459, 9350, 131416, 47617,
    )
    private val downMinute = listOf<Long>(
        60321, 42121, 56590, 40374, 51589, 60049, 69860, 4260180, 2407345, 2843577,
        1635753, 943628, 551220, 328691, 204952, 124569, 81159, 73374, 49462, 1468069,
        2680508, 3885718, 3965654, 3325904, 4042465, 4084166, 3425618, 3801706, 4074039, 3268289,
        3490110, 4064086, 2290133, 1425076, 567373, 53413, 51292, 37789, 42379, 51138,
        43429, 34830, 5627513, 3568086, 3939813, 2512361, 1604672, 1039958, 672382, 431357,
        279826, 187332, 151028, 126141, 96051, 76777, 64100, 59508, 3470713, 1981209,
    )
    private val upSession = listOf(13_025_391L, 70_886_402L, 42_088_207L)
    private val downSession = listOf(212_408_163L, 979_552_804L, 648_039_033L)

    val traffic = Traffic(
        upRate = upMinute.last(), downRate = downMinute.last(), upTotal = upSession.sum(), downTotal = downSession.sum(),
        upHistory = upMinute, downHistory = downMinute, activeFlows = 7, upPeak = 1_314_208, downPeak = 7_836_412,
    )
}
