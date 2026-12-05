package dev.doona.android.buildlogic

import org.gradle.api.GradleException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HonkRevisionTest {
    private val a = "2e04edcd7e870b4c8b3c9bc658f65b01165b2ece"
    private val b = "92211429afea6abb6ee834350d6ff9a5d8d331d2"
    private val honk = "https://github.com/Glassyiris/honk"
    private val core = "honk-core = { git = \"$honk\", rev = \"$a\" }"

    private fun parse(text: String) = honkRevision("[dependencies]\n$text", "Cargo.toml")
    private fun failure(text: String) = assertThrows(GradleException::class.java) { parse(text) }.message.orEmpty()

    @Test
    fun allHonkDependenciesShareTheFullForkRevision() {
        val other = "honk-outbound = { features = [\"socket-protect\"], rev = \"$a\", git = \"$honk\" }"
        assertEquals(a, parse("# $b\n$core\n$other # keep pins in sync"))
    }

    @Test
    fun absenceOfHonkFails() {
        assertTrue("no honk-* dependency" in failure("# $core\nhttp = \"1\""))
    }

    @Test
    fun oneGoodPinCannotHideAnUnpinnedOrForeignDependency() {
        for (bad in listOf(
            "{ git = \"$honk\" } # rev = \"$a\"", "{ git = \"$honk\", rev = \"2e04edcd\" }",
            "{ git = \"$honk\", branch = \"main\" }", "{ rev = \"$a\" }", "\"1\"",
            "{ git = \"https://github.com/daeuniverse/honk\", rev = \"$a\" }",
        )) {
            val message = failure("$core\nhonk-outbound = $bad")
            assertTrue(message, "honk-outbound" in message)
        }
        assertTrue("inline" in failure("$core\n[dependencies.honk-outbound]\nversion = '1'"))
    }

    @Test
    fun conflictingRevisionsNameBothCommits() {
        val message = failure("$core\nhonk-outbound = { git = \"$honk\", rev = \"$b\" }")
        assertTrue(message, "different revs" in message && a in message && b in message)
    }
}
