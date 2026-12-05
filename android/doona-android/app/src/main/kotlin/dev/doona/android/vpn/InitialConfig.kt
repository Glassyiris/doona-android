package dev.doona.android.vpn

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

internal object InitialConfig {
    fun prepare(root: File): File {
        val target = root.resolve("initial.dae")
        if (target.isFile) return target
        val template = checkNotNull(javaClass.getResourceAsStream("/dev/doona/android/templates/cn-direct.dae"))
            .bufferedReader().use { it.readText() }
        val staged = root.resolve(".initial.dae.tmp")
        try {
            staged.writeText(
                """
                |global {
                |    data_dir: ${literal(root.absolutePath)}
                |    nfqueue_enable: false
                |    preconnect_node_count: 0
                |    udp_warm_node_count: 0
                |    check_interval: 300s
                |}
                |assets { route: direct }
                |experimental {
                |    native_api {
                |        record_traffic: true
                |        record_memory: false
                |    }
                |}
                |
                """.trimMargin() + template,
            )
            Files.move(staged.toPath(), target.toPath(), ATOMIC_MOVE)
        } finally {
            staged.delete()
        }
        return target
    }

    // dae preserves backslashes. Choose a delimiter that the lexer closes only at the end;
    // inventing backslash escapes would silently select another data directory.
    private fun literal(value: String): String {
        require(value.none(Char::isISOControl))
        for (quote in listOf('\'', '"')) {
            var escaped = false
            var closed = false
            for (c in value) {
                if (!escaped && c == quote) {
                    closed = true
                    break
                }
                escaped = !escaped && c == '\\'
            }
            if (!closed && !escaped) return "$quote$value$quote"
        }
        error("Data directory cannot be represented as a quoted dae scalar")
    }
}
