package dev.doona.android.buildlogic

import org.gradle.api.GradleException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HonkRevisionTest {
    private val a = "31d1d37406c6c6dfd0e69aec4d1693ff5aa26b3e"
    private val b = "92211429afea6abb6ee834350d6ff9a5d8d331d2"
    private val honk = "https://github.com/Glassyiris/honk"

    private fun failure(toml: String): String =
        assertThrows(GradleException::class.java) { honkRevision(toml, "Cargo.toml") }.message.orEmpty()

    @Test
    fun inlineDependenciesGiveTheirSharedRevision() {
        val toml = """
            [dependencies]
            # honk-config = { git = "$honk", rev = "$b" }
            honk-core = { git = "$honk", rev = "$a", default-features = false, features = ["embedded", "rprx"] }
            honk-config = { git = "$honk", rev = "$a" }
            honk-outbound = { git = "$honk", rev = "$a", features = ["rprx"] }
            honk-other = { git = "https://github.com/daeuniverse/honk", rev = "$b" }
        """.trimIndent()
        assertEquals(a, honkRevision(toml, "Cargo.toml"))
    }

    @Test
    fun noHonkCoreDependencyFails() {
        val message = failure("[dependencies]\nhonk-config = { git = \"$honk\", rev = \"$a\" }\n" +
            "honk-core = { git = \"https://github.com/daeuniverse/honk\", rev = \"$a\" }")
        assertTrue(message, "no honk-core dependency on $honk" in message)
    }

    @Test
    fun aHonkDependencyWithoutAFullRevFails() {
        for (fields in listOf("git = \"$honk\"", "git = \"$honk\", rev = \"31d1d374\"", "git = \"$honk\", branch = \"main\"")) {
            val message = failure("[dependencies]\nhonk-core = { $fields }")
            assertTrue(message, "honk-core pins no full 40-hex rev" in message)
        }
    }

    @Test
    fun twoDifferentRevisionsFail() {
        val toml = "[dependencies]\nhonk-core = { git = \"$honk\", rev = \"$a\" }\n" +
            "honk-outbound = { git = \"$honk\", rev = \"$b\" }"
        val message = failure(toml)
        assertTrue(message, "pin different revs" in message && a in message && b in message)
    }
}
