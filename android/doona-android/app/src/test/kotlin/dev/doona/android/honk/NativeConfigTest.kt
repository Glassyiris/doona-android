package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class NativeConfigTest {
    private val honk = FakeHonk().apply {
        on("GET", "/api/v1/config", 200, HonkFixtures.body("config/editable"))
        on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-complete"))
    }

    @Test
    fun aReplacementNamesTheTextItReplacesAndWaitsForTheReload() = runTest {
        val config = NativeConfig(honk)
        val source = config.config().sources.single()
        assertEquals("routing {\n  fallback: direct\n}\n", source.content)
        config.replace(source, "routing {\n  fallback: block\n}\n")
        val put = honk.calls.single { it.method == "PUT" }
        assertEquals("{\"content\":\"routing {\\n  fallback: block\\n}\\n\"}", put.body)
        assertEquals(mapOf("If-Match" to "\"d1f62f00c6da9ec33956e66b8cc3b4670f164556fc12453193904af23451dec1\""), put.headers)
        assertEquals("GET /api/v1/operations/op-config-01", honk.calls.last().let { "${it.method} ${it.path}" })
    }

    /** honk's example of a rejected candidate: its diagnostic carries the span the editor marks. */
    @Test
    fun aRejectedCandidateCarriesTheSpanOfItsDiagnostic() {
        honk.on("POST", "/api/v1/config/validate", 200, HonkFixtures.body("config-validate/invalid"))
        val span = checkNotNull(NativeConfig(honk).validate(listOf("config.dae" to "global {")).diagnostics.single().span)
        assertEquals(listOf(1, 8, 1, 9), listOf(span.startLine, span.startColumn, span.endLine, span.endColumn))
    }

    @Test
    fun aFileChangedSinceItWasReadIsBusyAndAReloadThatFailsIsRefused() = runTest {
        val config = NativeConfig(honk)
        val source = config.config().sources.single()
        honk.on("PUT", "/api/v1/config/sources/source-main", 412, HonkFixtures.body("errors/stale-revision"))
        assertEquals(ErrorCode.Busy, failure { config.replace(source, "") })
        honk.on("PUT", "/api/v1/config/sources/source-main", 202, HonkFixtures.body("config-replace/queued"))
        honk.on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/reload-running").replace("\"running\"", "\"failed\""))
        assertEquals(ErrorCode.InvalidArgument, failure { config.replace(source, "") })
    }

    @Test
    fun aChangeHonkMayHaveTakenIsUnconfirmed() = runTest {
        val config = NativeConfig(honk)
        val source = config.config().sources.single()
        honk.on("GET", "/api/v1/operations/op-config-01", 200, HonkFixtures.body("operations/config-store-unavailable"))
        assertEquals(ErrorCode.Unconfirmed, failure { config.replace(source, "") })
        honk.on("GET", "/api/v1/operations/op-config-01", 503, HonkFixtures.body("errors/temporarily-unavailable"))
        assertEquals(ErrorCode.Unconfirmed, failure { config.replace(source, "") })
        honk.on("PUT", "/api/v1/config/sources/source-main", 503, HonkFixtures.body("errors/config-written-unavailable"))
        assertEquals(ErrorCode.Unconfirmed, failure { config.replace(source, "") })
        honk.on("PUT", "/api/v1/config/sources/source-main", 503, HonkFixtures.body("errors/temporarily-unavailable"))
        assertEquals(ErrorCode.Busy, failure { config.replace(source, "") })
    }

    @Test
    fun readsDatabaseRevisionsAboveIntRangeAndKeepsFileRevisionsNull() {
        val body = HonkFixtures.body("config/rv-config")
        val config = NativeConfig(honk)
        honk.on("GET", "/api/v1/config", 200, body.replace("\"revision\": 9", "\"revision\": 2147483648"))
        assertEquals(2147483648L, config.config().revision)
        honk.on("GET", "/api/v1/config", 200, body.replace("\"kind\": \"db\"", "\"kind\": \"file\"").replace("\"revision\": 9", "\"revision\": null").replace("\"parent\": 8", "\"parent\": null"))
        assertEquals(null, config.config().revision)
    }

    private suspend fun failure(call: suspend () -> Unit): ErrorCode {
        try {
            call()
        } catch (error: EngineException) {
            return error.code
        }
        throw AssertionError("no failure")
    }
}
