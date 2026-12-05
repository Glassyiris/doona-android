package dev.doona.android.data.geo

import android.content.Context
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.coroutines.coroutineContext

/** The single open barrier calls seed before honk can observe either file. A marker commits the pair. */
internal class GeoAssets(private val noBackupDir: () -> File, private val open: (String) -> InputStream) {
    constructor(context: Context) : this({ context.noBackupFilesDir }, { context.assets.open(it) })

    suspend fun seed() {
        val pins = try {
            open("geo/pins.json").bufferedReader().use { codec.decodeFromString<Pins>(it.readText()) }
        } catch (_: FileNotFoundException) {
            return // A deliberately offline APK with no bundled geo data.
        }
        val release = LocalDate.parse(pins.releaseDate)
        require(pins.files.keys == names && pins.files.values.all { it.valid() }) { "Invalid Geo pins" }
        val dir = noBackupDir()
        val stage = dir.resolve(".geo-seed-tmp")
        val marker = dir.resolve(".geo-seed-marker")
        // A kill between the two renames must never look like an online update. Until the marker
        // commits, this journal identifies the incomplete publication on every retry.
        val pending = dir.resolve(".geo-seed-pending")
        check(stage.deleteRecursively()) { "Cannot clear Geo staging directory" }
        if (!pending.exists() && current(dir, marker, release)) return
        Files.createDirectory(stage.toPath())
        try {
            for ((name, expected) in pins.files) copy(name, expected, stage.resolve(name))
            val receipt = stage.resolve("marker")
            receipt.writeText(codec.encodeToString(pins))
            val intent = stage.resolve("pending")
            intent.writeText(pins.releaseDate)
            publish(intent, pending)
            for (name in names) publish(stage.resolve(name), dir.resolve(name))
            publish(receipt, marker)
            Files.delete(pending.toPath())
        } finally {
            stage.deleteRecursively()
        }
    }

    private fun current(dir: File, marker: File, apk: LocalDate): Boolean {
        if (!marker.isFile) return false
        val prior = runCatching { codec.decodeFromString<Pins>(marker.readText()) }.getOrNull() ?: return false
        if (prior.files.keys != names) return false
        val dates = runCatching { LocalDate.parse(prior.releaseDate) }.getOrNull() ?: return false
        var updated = false
        for ((name, pin) in prior.files) {
            val dat = dir.resolve(name)
            if (!dat.isFile || dat.length() == 0L) return false
            // honk publishes complete online replacements by rename. A newer file belongs to it;
            // a same-generation file must still match the committed fingerprint.
            if (dat.lastModified() > marker.lastModified()) {
                updated = true
            } else if (!pin.matches(dat)) {
                return false
            }
        }
        return updated || dates >= apk
    }

    private suspend fun copy(name: String, expected: Fingerprint, destination: File) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        open("geo/$name").use { input ->
            destination.outputStream().use { output ->
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                }
                output.fd.sync()
            }
        }
        check(destination.length() == expected.bytes && digest.digest().toHexString() == expected.sha256) { "Invalid bundled Geo data" }
    }

    private fun publish(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    @Serializable
    private data class Pins(@SerialName("release_date") val releaseDate: String, val files: Map<String, Fingerprint>)

    @Serializable
    private data class Fingerprint(@SerialName("size_bytes") val bytes: Long, val sha256: String) {
        fun valid() = bytes > 0 && sha256.matches(Regex("[0-9a-f]{64}"))
        fun matches(file: File): Boolean {
            if (file.length() != bytes) return false
            val digest = MessageDigest.getInstance("SHA-256")
            java.security.DigestInputStream(file.inputStream(), digest).use { stream ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (stream.read(buffer) >= 0) { /* digest as read */ }
            }
            return digest.digest().toHexString() == sha256
        }
    }

    private companion object {
        val codec = Json { ignoreUnknownKeys = true }
        val names = setOf("geoip.dat", "geosite.dat")
    }
}
