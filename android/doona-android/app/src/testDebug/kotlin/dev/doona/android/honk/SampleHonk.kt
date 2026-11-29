package dev.doona.android.honk

import dev.doona.android.feature.traffic.RV_TRAFFIC_RANGE_SECONDS
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * honk serving the approved sample's traffic (rvSampleEngine's, as the `-sample.json` files of `honk/runtime`), so the screenshot
 * tests draw the pages from honk's reads with the numbers their goldens were approved on. [running] false is honk not
 * running: `/runtime` answers 503, and the samples it kept stay readable. [failing] makes every read fail. honk has kept
 * the sample's last 600 s, which hold its session peak 400 s ago: each range reads the part of them in its window with
 * that part's peaks, so 15 分 and 1 小時 have no samples before those 600 s.
 */
internal fun sampleHonk(running: Boolean = true, failing: Boolean = false): HonkFake {
    val honk = HonkFake()
    val unavailable = HonkExamples.UNAVAILABLE
    if (running && !failing) {
        honk.get(HonkExamples.RUNTIME_PATH, HonkExamples.fixture("runtime/runtime-sample.json"))
    } else {
        honk.on("GET", HonkExamples.RUNTIME_PATH, UNAVAILABLE, unavailable)
    }
    for (seconds in RV_TRAFFIC_RANGE_SECONDS) {
        val path = "/api/v1/runtime/traffic/history?window_seconds=$seconds&max_points=${minOf(seconds, NativeRuntime.MAX_POINTS)}"
        if (failing) honk.on("GET", path, UNAVAILABLE, unavailable) else honk.get(path, sampleHistory(seconds))
    }
    return honk
}

/** The kept samples of the last [seconds] as honk answers them: at most 600, so none is thinned, and the window's peaks. */
private fun sampleHistory(seconds: Int): String {
    val kept = Json.parseToJsonElement(HonkExamples.fixture("runtime/traffic-history-sample.json")).jsonObject
    val samples = kept.getValue("samples").jsonArray.takeLast(seconds)
    fun peak(rate: String) = JsonPrimitive(samples.mapNotNull { it.jsonObject[rate]?.jsonPrimitive?.contentOrNull?.toULong() }.maxOrNull()?.toString())
    return JsonObject(
        kept + mapOf(
            "window_seconds" to JsonPrimitive(seconds),
            "peak_upload_bytes_per_second" to peak("upload_bytes_per_second"),
            "peak_download_bytes_per_second" to peak("download_bytes_per_second"),
            "samples" to JsonArray(samples),
        ),
    ).toString()
}

private const val UNAVAILABLE = 503
