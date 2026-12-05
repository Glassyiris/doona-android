package dev.doona.android.data.geo

import android.content.Context
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The APK's GeoIP and GeoSite files (`assets/geo/`), put where honk reads them before it opens. A file is copied only
 * when it is missing there, through a temporary file and a rename, so it is whole or absent. Past that, honk's own
 * geodata update owns the files, and a copy never replaces one.
 */
internal class GeoAssets(private val open: (String) -> InputStream) {
    constructor(context: Context) : this(context.assets::open)

    /** Blocking; call it on IO. */
    fun install(dir: File) {
        for (name in NAMES) {
            val target = dir.resolve(name)
            if (target.isFile) continue
            val source = try {
                open("geo/$name")
            } catch (_: FileNotFoundException) {
                // Offline builds can omit the generated assets with -Pdoona.skipGeo=true.
                return
            }
            val temp = File(dir, "$name.tmp")
            source.use { input -> temp.outputStream().use(input::copyTo) }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        val NAMES = listOf("geoip.dat", "geosite.dat")
    }
}
