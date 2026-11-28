package dev.doona.android.engine.fake

/**
 * The sample honk tree of the configuration pages: an entry with three Linux-only settings and four groups, nodes with
 * an include of their own, two rule files (the plan's negative rule in `rules/lan.dae`, config-plan.md:89–92) and DNS.
 * Revision 9 is the head; 8 and 7 send `ai` through the US nodes, 9 through Japan's. Generic names only.
 */
internal object RvSampleConfig {
    /** 2026-11-22 10:24:00 UTC, the samples' now. */
    const val NOW = 1_795_343_040_000L
    private const val HOUR = 60 * 60 * 1000L
    private const val DAY = 24 * HOUR
    const val HEAD = 9

    const val ENTRY = "config.dae"
    private const val NODES = "nodes.dae"
    private const val OFFICE = "nodes/office.dae"
    const val CN = "rules/cn.dae"
    private const val LAN = "rules/lan.dae"
    const val DNS = "dns.dae"

    private val global = """
        global {
          tproxy_port: 12345
          lan_interface: docker0
          wan_interface: auto
          log_level: info
          tcp_check_url: 'http://cp.cloudflare.com'
          check_interval: 30s
        }
    """.trimIndent()

    private val entryIncludes = """
        include {
          nodes.dae
          rules/cn.dae
          rules/lan.dae
          dns.dae
        }
    """.trimIndent()

    private fun groups(aiKeyword: String) = """
        group {
          proxy {
            filter: subtag(feed)
            policy: min_moving_avg
          }

          # 影音
          media {
            filter: name(keyword: 'HK')
            policy: min
          }
          ai {
            filter: name(keyword: '$aiKeyword')
            policy: min_moving_avg
          }
          office {
            filter: subtag(office)
            policy: fixed(0)
          }
        }
    """.trimIndent()

    private val nodeIncludes = """
        include {
          nodes/office.dae
        }
    """.trimIndent()

    private val nodes = """
        subscription {
          feed: 'https://sub.example/a'
          backup: 'https://sub.example/b'
        }

        node {
          lab: 'socks5://10.0.0.2:1080'
        }
    """.trimIndent()

    private val office = """
        # 公司節點
        node {
          office-hk: 'trojan://office.example:443'
          office-jp: 'trojan://office.example:8443'
          office-sg: 'trojan://office.example:9443'
        }

        # 由 IT 維護
    """.trimIndent()

    /** `rules/cn.dae`; the draft of the source editor adds the wiki line and sends 影音 to `media`. */
    fun cn(target: String, wiki: Boolean) = listOfNotNull(
        "# 中國大陸直連",
        "routing {",
        "  domain(geosite:cn) -> direct",
        "  dip(geoip:cn) -> direct",
        "  domain(suffix: cn.example) -> direct",
        "",
        "  domain(keyword: 影音) -> $target",
        "  domain(suffix: video.example) -> media",
        "  domain(suffix: music.example) -> media",
        "",
        "  # 公司內網",
        "  domain(suffix: corp.example) -> direct",
        "  domain(suffix: wiki.corp.example) -> direct".takeIf { wiki },
        "  dip(10.8.0.0/16) -> direct",
        "",
        "  # 下載",
        "  domain(suffix: mirror.example) -> direct",
        "  domain(suffix: cdn.example) && l4proto(tcp) -> direct",
        "",
        "  domain(suffix: chat.example) -> proxy",
        "  domain(suffix: news.example) -> proxy",
        "}",
    ).joinToString("\n")

    const val LAN_RULE = "!pname(helper) && mac(00:11:22:33:44:55) -> block"

    private val lan = """
        routing {
          dip(192.168.0.0/16) -> direct
          $LAN_RULE
          dip(172.16.0.0/12) -> direct

          # 印表機
          dip(192.168.1.20) -> direct
          fallback: proxy
        }
    """.trimIndent()

    private val dns = """
        dns {
          upstream {
            local: 'udp://223.5.5.5:53'
            remote: 'tcp+udp://1.1.1.1:53'
            backup: 'https://dns.example/dns-query'
          }
          routing {
            request {
              qname(geosite: category-ads-all) -> reject
              qname(geosite:cn) -> local
              qname(suffix: corp.example) -> local
              qname(suffix: lan) -> asis
              fallback: remote
            }
            response {
              upstream(remote) && ip(geoip: private) -> backup
            }
          }
        }
    """.trimIndent()

    val exported = "$global\n\n\n${groups("JP")}\n\n$nodes\n$office\n${cn("proxy", false)}\n$lan\n$dns\n"

    fun texts(aiKeyword: String = "JP", cnTarget: String = "proxy", wiki: Boolean = false): Map<String, String> = mapOf(
        ENTRY to "$global\n\n$entryIncludes\n\n${groups(aiKeyword)}",
        NODES to "$nodeIncludes\n\n$nodes",
        OFFICE to office,
        CN to cn(cnTarget, wiki),
        LAN to lan,
        DNS to dns,
    )

    val appliedTimes = listOf(
        NOW - 2 * HOUR, NOW - DAY - 13 * HOUR, NOW - DAY - 15 * HOUR,
        NOW - 3 * DAY - 2 * HOUR, NOW - 5 * DAY - 4 * HOUR, NOW - 6 * DAY - HOUR,
        NOW - 9 * DAY - 7 * HOUR, NOW - 12 * DAY - 3 * HOUR, NOW - 12 * DAY - 5 * HOUR,
    )

    const val HOSTS_PATH = "/etc/hosts"
}
