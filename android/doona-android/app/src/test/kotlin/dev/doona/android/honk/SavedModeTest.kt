package dev.doona.android.honk

import dev.doona.android.data.settings.AppSettings
import dev.doona.android.data.settings.MemoryPreferences
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.Mode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SavedModeTest {
    private val honk = HonkFake().apply {
        get("/api/v1/groups", """[{"id":"new-id","name":"Proxy"}]""")
        on("PUT", HonkFixtures.MODE_PATH, 200, HonkFixtures.body("runtime-mode/rv-sample-global"))
    }

    private fun sent() = honk.calls.filter { it.method == "PUT" }.map { it.body }

    @Test
    fun aPinnedGroupIsSavedByNameAndSentByTheIdItHasNow() {
        val settings = AppSettings(MemoryPreferences())
        val running = nativeJson.decodeFromString(HonkRuntimeMode.serializer(), HonkFixtures.body("runtime-mode/rv-sample-global"))
        val saved = runBlocking {
            settings.setRouteMode(checkNotNull(running.saved()))
            settings.routeMode()
        }
        assertEquals(SavedMode(Mode.Global, "group", "Proxy"), saved)
        honk.restoreMode(checkNotNull(saved))
        assertEquals(listOf("""{"mode":"global","target":{"kind":"group","id":"new-id"}}"""), sent())
    }

    @Test
    fun aPinnedNodeAndDirectAreSentAsSaved() {
        honk.restoreMode(SavedMode(Mode.Global, "node", "n1"))
        honk.restoreMode(SavedMode(Mode.Direct))
        assertEquals(listOf("""{"mode":"global","target":{"kind":"node","id":"n1"}}""", """{"mode":"direct","target":null}"""), sent())
    }

    @Test
    fun ruleModeAndAGroupThatIsGoneSendNothing() {
        honk.restoreMode(SavedMode(Mode.Rule))
        honk.restoreMode(SavedMode(Mode.Global, "group", "Removed"))
        assertEquals(emptyList<String?>(), sent())
    }

    @Test
    fun aConfigurationChangeReliesOnHonkToPreserveModeNatively() {
        honk.on("GET", "/op", 200, HonkFixtures.body("operations/reload-complete"))
        runBlocking { honk.changed("/op") }
        honk.on("GET", "/refused", 200, HonkFixtures.body("operations/reload-complete").replace("\"succeeded\"", "\"failed\""))
        assertThrows(EngineException::class.java) { runBlocking { honk.changed("/refused") } }
        assertEquals(emptyList<String?>(), sent())
    }

    @Test
    fun aNodeThatIsGoneIsRefused() {
        val refusing = HonkFake().apply { on("PUT", HonkFixtures.MODE_PATH, 422, "{}") }
        assertThrows(EngineException::class.java) { refusing.restoreMode(SavedMode(Mode.Global, "node", "gone")) }
    }
}
