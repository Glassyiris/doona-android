package dev.doona.android.report

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The exports' tokens: a pick is kept on disk before anything waits, a save that fails is tried again, and a file this version cannot read stays. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportPicksTest : ExportFixture() {
    @Test
    fun `a token save that fails once is tried again before the export fails`() = runTest {
        // An empty directory holds the part's name: the first try fails and removes it, the second succeeds.
        tmp.root.resolve(tokensFile.name + ".part").mkdirs()
        appCrash(1_795_300_150_000)
        assertNotNull(export(fixtureEngine()).build())
    }

    @Test
    fun `a pick whose note fails once is noted on the second try, so a clear that failed is tried again`() = runTest {
        val crash = appCrash(1_795_300_150_000)
        val export = export(fixtureEngine())
        val ready = export.build()!!
        tmp.root.resolve(tokensFile.name + ".part").mkdirs()
        // A mark that cannot be read fails the clear.
        mark.writeText("x")
        export.picked(ready.token)
        advanceUntilIdle()
        assertTrue(crashDir.resolve(crash).exists())
        assertTrue(mark.delete())
        export(fixtureEngine()).sweep()
        advanceUntilIdle()
        assertFalse(crashDir.resolve(crash).exists())
    }

    @Test
    fun `a pick that cannot be noted clears nothing and is logged, and the next save notes it for the start after`() = runTest {
        val crash = appCrash(1_795_300_150_000)
        val export = export(fixtureEngine())
        val ready = export.build()!!
        // A directory with a file in it holds the part's name: neither try can write it or remove it.
        val blocked = tmp.root.resolve(tokensFile.name + ".part").apply { mkdirs() }
        blocked.resolve("held").writeText("x")
        export.picked(ready.token)
        advanceUntilIdle()
        assertTrue("cleared with the pick on no disk", crashDir.resolve(crash).exists())
        assertTrue(AppEvents.snapshot().toString(), AppEvents.snapshot().any { it.text == ExportTokens.PICK_UNSAVED })
        export(fixtureEngine()).sweep()
        advanceUntilIdle()
        assertTrue("a start found a pick that was never saved", crashDir.resolve(crash).exists())
        assertTrue(blocked.deleteRecursively())
        // The next export's token is saved with the pick.
        assertNotNull(export.build())
        export(fixtureEngine()).sweep()
        advanceUntilIdle()
        assertFalse(crashDir.resolve(crash).exists())
    }

    @Test
    fun `a pick that comes while the tokens cannot be read clears nothing and is logged, and the next save notes it`() = runTest {
        val crash = appCrash(1_795_300_150_000)
        val export = export(fixtureEngine())
        val ready = export.build()!!
        assertTrue(tokensFile.setReadable(false))
        try {
            export.picked(ready.token)
            advanceUntilIdle()
        } finally {
            tokensFile.setReadable(true)
        }
        assertTrue(crashDir.resolve(crash).exists())
        assertTrue(AppEvents.snapshot().toString(), AppEvents.snapshot().any { it.text == ExportTokens.PICK_UNSAVED })
        assertNotNull(export.build())
        export(fixtureEngine()).sweep()
        advanceUntilIdle()
        assertFalse(crashDir.resolve(crash).exists())
    }

    @Test
    fun `a tokens file this version cannot decode is kept as it is, the export fails, and a code is logged`() = runTest {
        val later = """[{"token":"t1","names":["1795300140000.txt"],"mark":1795300140000,"picked":true,"sheet":"a later version's"}]"""
        tokensFile.writeText(later)
        appCrash(1_795_300_150_000)
        assertNull(export(fixtureEngine()).build())
        export(fixtureEngine()).sweep()
        advanceUntilIdle()
        assertEquals(later, tokensFile.readText())
        assertTrue(AppEvents.snapshot().toString(), AppEvents.snapshot().any { it.text == ExportTokens.TOKENS_UNDECODABLE })
    }
}
