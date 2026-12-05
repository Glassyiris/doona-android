package dev.doona.android.data.geo

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The APK's GeoIP and GeoSite files (`assets/geo/`, their sizes in its `pins.json`), put where honk reads them before it
 * opens. A file is copied when it is missing there or its size differs from the APK's, through a temporary file and a
 * rename, so a copy cut short is repaired at the next start. Past that, honk's own geodata update owns the files.
 */
internal class GeoAssets(private val open: (String) -> InputStream) {
    constructor(context: Context) : this(context.assets::open)

    /** Blocking; call it on IO. */
    fun install(dir: File) {
        val pins = try {
            open("geo/pins.json").use { it.readBytes() }
        } catch (_: FileNotFoundException) {
            // Offline builds can omit the generated assets with -Pdoona.skipGeo=true.
            return
        }
        val sizes = json.decodeFromString<Pins>(pins.decodeToString()).files
        for (name in NAMES) {
            val target = dir.resolve(name)
            if (!target.isFile || target.length() != sizes.getValue(name).sizeBytes) copy(name, target)
        }
    }

    private fun copy(name: String, target: File) {
        val temp = File(target.parentFile, "$name.tmp")
        open("geo/$name").use { source -> temp.outputStream().use(source::copyTo) }
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Serializable
    private data class Pins(val files: Map<String, Pin>)

    @Serializable
    private data class Pin(@SerialName("size_bytes") val sizeBytes: Long)

    private companion object {
        val NAMES = listOf("geoip.dat", "geosite.dat")
        val json = Json { ignoreUnknownKeys = true }
    }
}
