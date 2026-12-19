package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.settings.RvLogLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The reads and writes honk be5883166 added: where each goes, what it carries and how a refusal reads. */
class NativeAdditionsTest {
    private val honk = HonkFake()

    @Test
    fun theNewReadsDecodeTheirReplies() {
        honk.get("/api/v1/x-honk/dns/stats", HonkFixtures.body("dns-stats/running"))
        honk.get("/api/v1/x-honk/dns/upstreams", HonkFixtures.body("dns-upstreams/running"))
        honk.get("/api/v1/nodes/node-hk-01", HonkFixtures.body("node-detail/node-hk-01"))
        honk.on("POST", "/api/v1/x-honk/nodes/preview", 200, HonkFixtures.body("node-preview/mixed"))

        assertEquals(1200L, NativeRuntime(honk).dnsStats().counters["cache_hit"])
        assertEquals(listOf("alidns", "local"), NativeRouting(honk).dnsUpstreams().upstreams.map { it.name })
        assertEquals(2, NativeCatalog(honk).node("node-hk-01").health.single().history.size)
        assertEquals(1, NativeCatalog(honk).previewLinks("ss://a#hk").importableCount)
        assertEquals("""{"text":"ss://a#hk"}""", honk.calls.last().body)
    }

    @Test
    fun aGroupWithoutMembersIsNeverSent() {
        val create = HonkGroupCreate("jp", HonkGroupPolicy("selector", "selector"), emptyList())
        val refused = assertThrows(EngineException::class.java) { NativeGroupConfig(honk).createGroup(create) }
        assertEquals(ErrorCode.InvalidArgument, refused.code)
        assertEquals(emptyList<HonkFake.Call>(), honk.calls)
    }

    @Test
    fun theLogLevelOverrideIsVersioned() {
        val version = "6f1c2f4e-5b3a-4c1e-9a53-0d6f1f2b7a11"
        honk.on("PATCH", "/api/v1/runtime/settings", 200, HonkFixtures.body("runtime-settings/level-overridden"))
        honk.on("PATCH", "/api/v1/runtime/settings", 412, HonkFixtures.body("errors/stale-revision"))
        val settings = NativeSettings(honk)

        assertEquals(version, settings.overrideLogLevel(RvLogLevel.Debug))
        val moved = assertThrows(EngineException::class.java) { settings.overrideLogLevel(RvLogLevel.Info, ifMatch = version) }

        assertEquals(ErrorCode.Conflict, moved.code)
        assertEquals(listOf(null, "\"$version\""), honk.calls.map { it.headers["If-Match"] })
    }
}
