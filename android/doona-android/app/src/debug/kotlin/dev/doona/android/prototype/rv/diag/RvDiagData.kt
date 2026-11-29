package dev.doona.android.prototype.rv.diag

import androidx.compose.runtime.Composable
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvPlace
import dev.doona.android.feature.diagnostics.RvApiVersion
import dev.doona.android.feature.diagnostics.RvCoverage
import dev.doona.android.feature.diagnostics.RvDnsAnswer
import dev.doona.android.feature.diagnostics.RvDnsCacheEntry
import dev.doona.android.feature.diagnostics.RvDnsLogRecord
import dev.doona.android.feature.diagnostics.RvDnsResult
import dev.doona.android.feature.diagnostics.RvEvent
import dev.doona.android.feature.diagnostics.RvFact
import dev.doona.android.feature.diagnostics.RvFlow
import dev.doona.android.feature.diagnostics.RvFlowMap
import dev.doona.android.feature.diagnostics.RvFlowOut
import dev.doona.android.feature.diagnostics.RvFlowState
import dev.doona.android.feature.diagnostics.RvFlowStep
import dev.doona.android.feature.diagnostics.RvLevel
import dev.doona.android.feature.diagnostics.RvLogRecord
import dev.doona.android.feature.diagnostics.RvMapTile
import dev.doona.android.feature.diagnostics.RvOverview
import dev.doona.android.feature.model.RvLabel
import dev.doona.android.prototype.rv.data.RV_NOW
import dev.doona.android.prototype.rv.samples.sampleText
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The sample data of the diagnostic pages, in the shapes honk's native API returns (pr/483 `doc/en/reference/api.md`). */
internal object RvDiagData {
    private val streaming @Composable get() = w("串流", "Streaming")
    private val ai @Composable get() = w("AI")
    private val main @Composable get() = w("主節點", "Main node")
    private val direct @Composable get() = w("直連", "Direct")
    private val block @Composable get() = w("拒絕", "Reject")
    private const val HK = "Hong Kong 02"
    private const val TOKYO = "Tokyo 01"
    private const val SINGAPORE = "Singapore 03"
    private const val YOUTUBE = "com.google.android.youtube"
    private const val SECOND = 1_000L
    const val MINUTE = 60_000L

    /** The trace of the first flow: input, route, dial mode, outbound and connection, a few microseconds apart. */
    private val youtubeSteps: List<RvFlowStep>
        @Composable get() = run {
            val at = RV_NOW - 8 * SECOND
            listOf(
                RvFlowStep(
                    w("輸入", "Input"),
                    at,
                    0,
                    listOf(
                        RvFact(w("裝置", "Device"), w("172.19.0.1:41822")),
                        RvFact(w("目標位址", "Target address"), w("142.250.196.206:443")),
                        RvFact(w("網域", "Domain"), w("www.youtube.com")),
                        RvFact(w("網域來源", "Domain source"), w("TLS SNI")),
                        RvFact(w("協定", "Protocol"), w("TCP")),
                        RvFact(w("UID"), w("10187")),
                    ),
                ),
                RvFlowStep(
                    w("路由", "Route"),
                    at,
                    41,
                    listOf(
                        RvFact(w("鏈", "Chain"), w("routing")),
                        RvFact(w("平面", "Plane"), w("使用者空間", "Userspace")),
                        RvFact(w("規則", "Rule"), w("domain(geosite:youtube)")),
                        RvFact(w("出站", "Outbound"), streaming),
                        RvFact(w("must"), w("否", "No")),
                    ),
                ),
                RvFlowStep(
                    w("撥號模式", "Dial mode"),
                    at,
                    58,
                    listOf(
                        RvFact(w("撥號目標", "Dial target"), w("domain → www.youtube.com:443")),
                        RvFact(w("驗證", "Verification"), w("不需要", "Not required")),
                    ),
                ),
                RvFlowStep(
                    w("出站", "Outbound"),
                    at,
                    212,
                    listOf(
                        RvFact(w("出站", "Outbound"), w("串流 → $HK", "Streaming → $HK")),
                        RvFact(w("選擇路徑", "Selection path"), w("streaming → $HK")),
                        RvFact(w("末端節點 ID", "Leaf node ID"), w("hk-02")),
                        RvFact(w("目標", "Target"), w("www.youtube.com:443")),
                        RvFact(w("狀態", "State"), w("成功", "Succeeded")),
                    ),
                ),
                RvFlowStep(
                    w("連線", "Connection"),
                    at + 48,
                    48_306,
                    listOf(
                        RvFact(w("狀態", "State"), w("進行中", "Active")),
                        RvFact(w("里程碑", "Milestone"), w("目標已確認", "Target confirmed")),
                    ),
                ),
            )
        }

    /** Eight flows of the last minutes, newest first: proxied, direct, blocked, failed and one with a partial trace. */
    val flows: List<RvFlow>
        @Composable get() = listOf(
            RvFlow(
                "f-7c21", "www.youtube.com", 443, "YouTube", YOUTUBE, udp = false, "domain(geosite:youtube)", RvFlowOut(streaming, HK), RvFlowState.Active,
                RV_NOW - 8 * SECOND, revision = 6, connectionId = "c-2214", steps = youtubeSteps,
            ),
            RvFlow("f-7c1e", "chatgpt.com", 443, "ChatGPT", "com.openai.chatgpt", udp = false, "domain(suffix:chatgpt.com)", RvFlowOut(ai, TOKYO), RvFlowState.Active, RV_NOW - 140 * SECOND),
            RvFlow(
                "f-7c18", "rr3---sn-a5mekn6d.googlevideo.com", 443, "YouTube", YOUTUBE, udp = true, "domain(geosite:youtube)", RvFlowOut(streaming, HK),
                RvFlowState.Active, RV_NOW - 3 * MINUTE,
            ),
            RvFlow("f-7c11", "ad.doubleclick.net", 443, "Chrome", "com.android.chrome", udp = false, "domain(geosite:category-ads-all)", RvFlowOut(block), RvFlowState.Blocked, RV_NOW - 4 * MINUTE),
            RvFlow(
                "f-7c0b", "91.108.56.130", 443, "Telegram", "org.telegram.messenger", udp = false, "dip(91.108.56.0/22)", RvFlowOut(main, SINGAPORE), RvFlowState.Active,
                RV_NOW - 5 * MINUTE, recomputed = true, complete = false, missing = listOf(w("中途開始記錄", "Recording started late")),
            ),
            RvFlow("f-7c02", "imap.gmail.com", 993, "Gmail", "com.google.android.gm", udp = false, "fallback", RvFlowOut(main, SINGAPORE), RvFlowState.Failed, RV_NOW - 6 * MINUTE),
            RvFlow("f-7bf4", "szshort.weixin.qq.com", 443, "WeChat", "com.tencent.mm", udp = false, "dip(geoip:cn)", RvFlowOut(direct), RvFlowState.Closed, RV_NOW - 7 * MINUTE),
            RvFlow("f-7be9", "time.android.com", 123, "Android", "android", udp = true, "l4proto(udp) && dport(123)", RvFlowOut(direct), RvFlowState.Closed, RV_NOW - 9 * MINUTE),
        )

    /** The map of [flows]: seven rules, five outbounds, three nodes. */
    val map: RvFlowMap
        @Composable get() = RvFlowMap(
            rules = listOf(
                RvMapTile(w("domain(geosite:youtube)"), w("→ 串流", "→ Streaming"), 2, code = true),
                RvMapTile(w("dip(91.108.56.0/22)"), w("→ 主節點", "→ Main node"), 1, code = true),
                RvMapTile(w("fallback"), w("→ 主節點", "→ Main node"), 1, code = true),
                RvMapTile(w("domain(suffix:chatgpt.com)"), w("→ AI"), 1, code = true),
                RvMapTile(w("dip(geoip:cn)"), w("→ 直連", "→ Direct"), 1, code = true),
                RvMapTile(w("l4proto(udp) && dport(123)"), w("→ 直連", "→ Direct"), 1, code = true),
                RvMapTile(w("domain(geosite:category-ads-all)"), w("→ 拒絕", "→ Reject"), 1, code = true),
            ),
            devices = listOf(RvMapTile(w("172.19.0.1"), w("→ 串流、主節點、AI、直連、拒絕", "→ Streaming, Main node, AI, Direct, Reject"), 8)),
            outbounds = listOf(
                RvMapTile(streaming, w("手動選擇 → $HK", "Manual → $HK"), 2),
                RvMapTile(main, w("手動選擇 → $SINGAPORE", "Manual → $SINGAPORE"), 2),
                RvMapTile(direct, null, 2, glyph = R.drawable.rv_sym_arrow_right_alt),
                RvMapTile(ai, w("手動選擇 → $TOKYO", "Manual → $TOKYO"), 1),
                RvMapTile(block, null, 1, glyph = R.drawable.rv_sym_block),
            ),
            nodes = listOf(
                RvMapTile(w(HK), w("← 串流 / 48 ms", "← Streaming / 48 ms"), 2, RvPlace.HK),
                RvMapTile(w(SINGAPORE), w("← 主節點 / 182 ms", "← Main node / 182 ms"), 2, RvPlace.SG),
                RvMapTile(w(TOKYO), w("← AI / 62 ms"), 1, RvPlace.JP),
            ),
        )

    /** honk on a phone: userspace TCP, UDP and intercepted DNS are partial, the kernel's populations none. */
    val coverage @Composable get() = listOf(
        RvCoverage(w("使用者空間 TCP", "Userspace TCP"), w("部分", "Partial")),
        RvCoverage(w("使用者空間 UDP", "Userspace UDP"), w("部分", "Partial")),
        RvCoverage(w("DNS 攔截", "DNS interception"), w("部分", "Partial")),
        RvCoverage(w("核心直連", "Kernel direct"), w("無", "None")),
        RvCoverage(w("核心封鎖", "Kernel block"), w("無", "None")),
        RvCoverage(w("核心旁路", "Kernel bypass"), w("無", "None")),
    )

    private val byRules @Composable get() = w("DNS 路由規則", "DNS routing rules")
    private val byDefault @Composable get() = w("預設", "Default")

    /** `www.youtube.com` A through Google's DoH upstream, a miss: the CNAME and the two addresses under it. */
    private val queryA @Composable get() = RvDnsResult(
        "www.youtube.com.",
        "A",
        "NOERROR",
        cached = false,
        "googledns",
        byRules,
        null,
        38,
        listOf(
            RvDnsAnswer(null, "CNAME", 86_400, "youtube-ui.l.google.com."),
            RvDnsAnswer("youtube-ui.l.google.com.", "A", 300, "142.250.196.206"),
            RvDnsAnswer("youtube-ui.l.google.com.", "A", 300, "142.250.196.238"),
        ),
    )
    val query @Composable get() = listOf(queryA, RvDnsResult(queryA.domain, "AAAA", "TIMEOUT", false, null, byRules, null, 9_962, emptyList()))

    /** Total usage is independent of the unexpired entries returned on this page. */
    const val CACHE_ENTRIES = 1_284
    const val CACHE_CAPACITY = 4_096
    val cache = listOf(
        RvDnsCacheEntry("www.youtube.com.", "A", "NOERROR", RV_NOW + 5 * MINUTE, RV_NOW + 10 * MINUTE),
        RvDnsCacheEntry("www.youtube.com.", "AAAA", "NOERROR", RV_NOW + 5 * MINUTE, RV_NOW + 10 * MINUTE),
        RvDnsCacheEntry("chatgpt.com.", "HTTPS", "NOERROR", RV_NOW + 2 * MINUTE, null),
        RvDnsCacheEntry("szshort.weixin.qq.com.", "A", "NOERROR", RV_NOW + 9 * MINUTE, RV_NOW + 14 * MINUTE),
        RvDnsCacheEntry("ipv6.msftconnecttest.com.", "AAAA", "NODATA", RV_NOW + 3 * MINUTE, null),
        RvDnsCacheEntry("telemetry.invalid.", "A", "NXDOMAIN", RV_NOW + 1 * MINUTE, null),
        RvDnsCacheEntry("time.android.com.", "A", "NOERROR", RV_NOW + 12 * MINUTE, RV_NOW + 17 * MINUTE),
    )

    const val LOG_RETAINED = 512
    val dnsLog @Composable get() = listOf(
        RvDnsLogRecord("www.youtube.com.", "A", "172.19.0.1:38211", "NOERROR", false, "googledns", byRules, null, 38, RV_NOW - 9 * SECOND, queryA.answers),
        RvDnsLogRecord(
            "www.youtube.com.", "AAAA", "172.19.0.1:38212", "NOERROR", true, null, byRules, null, 0, RV_NOW - 9 * SECOND,
            listOf(RvDnsAnswer(null, "CNAME", 86_400, "youtube-ui.l.google.com."), RvDnsAnswer("youtube-ui.l.google.com.", "AAAA", 300, "2404:6800:4012:5::200e")),
        ),
        RvDnsLogRecord("chatgpt.com.", "HTTPS", "172.19.0.1:40116", "NOERROR", false, "cloudflare", byDefault, null, 52, RV_NOW - 140 * SECOND, listOf(RvDnsAnswer(null, "HTTPS", 300, "1 . alpn=h3,h2"))),
        RvDnsLogRecord("telemetry.invalid.", "A", "172.19.0.1:40502", "NXDOMAIN", false, "alidns", byDefault, null, 21, RV_NOW - 3 * MINUTE, emptyList()),
        RvDnsLogRecord("imap.gmail.com.", "A", "172.19.0.1:36004", "SERVFAIL", false, "googledns", byRules, null, 5_000, RV_NOW - 6 * MINUTE, emptyList()),
        RvDnsLogRecord("szshort.weixin.qq.com.", "A", "172.19.0.1:35870", "NOERROR", false, "alidns", byRules, null, 14, RV_NOW - 7 * MINUTE, listOf(RvDnsAnswer(null, "A", 600, "183.3.226.35"))),
        RvDnsLogRecord("time.android.com.", "A", "172.19.0.1:33178", "NOERROR", true, null, byDefault, null, 0, RV_NOW - 9 * MINUTE, listOf(RvDnsAnswer(null, "A", 1_800, "216.239.35.4"))),
        RvDnsLogRecord("dns.google.", "A", null, "NOERROR", false, "alidns", byDefault, null, 12, RV_NOW - 10 * MINUTE, listOf(RvDnsAnswer(null, "A", 300, "8.8.8.8"))),
    )

    /** The log: info and above as honk records it, with one gap; most messages are withheld as honk withholds them. */
    private const val WITHHELD = "[message withheld: not audited for native disclosure]"
    val logs = listOf(
        RvLogRecord(RV_NOW - 47 * SECOND, RvLevel.Warn, "honk_core::outbound::health", WITHHELD),
        RvLogRecord(RV_NOW - 2 * MINUTE, RvLevel.Error, "honk_core::outbound::dial", WITHHELD),
        RvLogRecord(RV_NOW - 2 * MINUTE, RvLevel.Info, null, "", gap = true),
        RvLogRecord(
            RV_NOW - 3 * MINUTE,
            RvLevel.Info,
            "honk_core::control::runtime",
            "Standalone DNS listener started",
            buildJsonObject {
                put("native_withheld_fields", true)
                put("tcp", false)
                put("udp", true)
            },
        ),
        RvLogRecord(RV_NOW - 3 * MINUTE, RvLevel.Info, "honk_core", "native API listener ready", buildJsonObject { put("native_withheld_fields", true) }),
        RvLogRecord(RV_NOW - 3 * MINUTE, RvLevel.Warn, "honk_core::dns::upstream", WITHHELD),
    )

    /** Events, newest first, runtime updates left out as the page's default kind leaves them out. */
    val events @Composable get() = listOf(
        RvEvent(w("流程更新", "Flow updated"), w("f-7c21，修訂：6", "f-7c21, revision 6"), RV_NOW - 8 * SECOND),
        RvEvent(w("流程更新", "Flow updated"), w("f-7c1e，修訂：3", "f-7c1e, revision 3"), RV_NOW - 21 * SECOND),
        RvEvent(
            w("流程記錄遺失", "Flow records lost"),
            w("原因：記錄已達保留上限，本次記錄期間累計捨棄：12", "Reason: retention limit reached, 12 dropped this recording"),
            RV_NOW - 2 * MINUTE,
        ),
        RvEvent(w("操作更新", "Operation updated"), w("op-19，狀態：succeeded", "op-19, status: succeeded"), RV_NOW - 3 * MINUTE),
        RvEvent(w("組態生效", "Configuration active"), w("41 至 42", "41 to 42"), RV_NOW - 3 * MINUTE),
        RvEvent(w("串流就緒", "Stream ready"), w("cursor e1:4f2a"), RV_NOW - 4 * MINUTE),
    )

    /** 總覽: honk 0.9.3 up 2 h 13 min, the counters since it started, no cgroup limit, every feature on. */
    private const val UPTIME_S = 8_035L
    private const val RELOADED_AT = RV_NOW - 1_309_000L
    val overview: RvOverview
        @Composable get() = RvOverview(
            state = RvLabel.Res(R.string.rv_diag_running),
            engine = "honk 0.9.3",
            config = "7f3c2a1",
            uptimeS = UPTIME_S,
            cpuPercent = 3.2,
            reloadAtMs = RELOADED_AT,
            reloadOk = true,
            profile = RvLabel.Res(R.string.rv_diag_full_observability),
            api = RvApiVersion("native", 1, "stable"),
            build = "a348c47",
            target = "aarch64-linux-android",
            instance = "3f9e2c41",
            startedAtMs = RV_NOW - UPTIME_S * SECOND,
            activatedAtMs = RELOADED_AT,
            tcp = 23,
            udp = 4,
            total = 27,
            up = 48_204_117,
            down = 1_312_884_906,
            rateWindow = "1",
            counterSinceMs = RV_NOW - UPTIME_S * SECOND,
            scope = RvLabel.Res(R.string.rv_diag_visible_traffic),
            rss = 86_412_288,
            cgroupUsed = 112_197_632,
            cgroupLimitRead = true,
            cgroupScope = RvLabel.Res(R.string.rv_diag_this_service),
            high = 0,
            oom = 0,
            oomKill = 0,
            datapathKind = RvLabel.Res(R.string.rv_diag_userspace),
            datapathState = RvLabel.Text("active"),
            visibility = RvLabel.Res(R.string.rv_diag_partial_2),
            features = listOf(
                w("DNS 查詢", "DNS query"),
                w("DNS 快取", "DNS cache"),
                w("DNS 記錄", "DNS log"),
                w("DNS 規則", "DNS rules"),
                w("路由追蹤", "Routing trace"),
                w("延遲探測", "Latency probes"),
                w("出站計數", "Outbound counters"),
                w("流量歷史", "Traffic history"),
                w("記憶體歷史", "Memory history"),
                w("組態驗證", "Configuration check"),
                w("重新載入", "Reload"),
            ).map { it to true },
        )
}

/** A sample word in zh-TW and English, or one both write alike. */
@Composable
private fun w(zh: String, en: String = zh): RvLabel = RvLabel.Text(sampleText(zh, en))
