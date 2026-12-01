package dev.doona.android.prototype.rv.config

import dev.doona.android.feature.config.RvConfigData
import dev.doona.android.feature.config.RvConfigSourceData

/**
 * What the sample's configuration files ([RvConfigData.files]) hold, for 設定檔's source editor: the entry's lines 2–4
 * are the Linux-only settings 已略過 lists and its `media` group the one the check's diff changes; line 3 of
 * `rules/lan.dae` is the skipped negative rule; `rules/cn.dae` is [RvConfigSourceData]'s; `dns.dae` holds DNS 規則's
 * statements ([RV_DNS_FILE], from [RV_DNS_FIRST_LINE] on) and DNS 伺服器's servers.
 */
internal val rvConfigTexts: Map<String, String> = mapOf(
    RvConfigData.ENTRY to listOf(
        "global {",
        "  tproxy_port: 12345",
        "  lan_interface: docker0",
        "  wan_interface: auto",
        "  log_level: info",
        "  tcp_check_url: 'http://cp.cloudflare.com'",
        "  check_interval: 30s",
        "}",
        "",
        "include {",
        "  nodes.dae",
        "  rules/cn.dae",
        "  rules/lan.dae",
        "  dns.dae",
        "}",
        "",
        "subscription {",
        "  home: 'https://sub.example/home'",
        "  travel: 'https://sub.example/travel'",
        "}",
        "",
        "group {",
        "  proxy { policy: min_moving_avg }",
        "  media {",
        "    filter: name(keyword: 'HK')",
        "    policy: min",
        "  }",
        "  ai {",
        "    filter: name(keyword: 'JP')",
        "    policy: min_moving_avg",
        "  }",
        "}",
        "",
        "routing {",
        "  fallback: proxy",
        "}",
    ),
    RvConfigData.NODES to listOf(
        "# 手動加入的節點",
        "node {",
        "  hk01: 'trojan://hk01.example:443'",
        "  hk02: 'trojan://hk02.example:443'",
        "  jp01: 'vmess://jp01.example:443'",
        "  sg01: 'ss://sg01.example:8388'",
        "  us01: 'trojan://us01.example:443'",
        "}",
        "",
        "include {",
        "  nodes/office.dae",
        "}",
    ),
    "nodes/office.dae" to listOf(
        "# 公司內網",
        "node {",
        "  office: 'socks5://10.8.0.2:1080'",
        "  office-backup: 'socks5://10.8.0.3:1080'",
        "}",
        "",
        "# 只在公司網路使用",
        "# 群組在 config.dae",
    ),
    RvConfigSourceData.CN to RvConfigSourceData.clean.lines(),
    RvConfigData.LAN to listOf(
        "# 區域網路",
        "routing {",
        "  !pname(helper) && mac(00:11:22:33:44:55) -> block",
        "  dip(192.168.0.0/16) -> direct",
        "  dip(172.16.0.0/12) -> direct",
        "  dip(10.0.0.0/8) -> direct",
        "  domain(suffix: lan) -> direct",
        "  domain(suffix: local) -> direct",
        "}",
    ),
    RV_DNS_FILE to listOf(
        "dns {",
        "  upstream {",
        "    local: 'udp://223.5.5.5:53'",
        "    remote: 'tcp+udp://1.1.1.1:53'",
        "    backup: 'https://dns.example/dns-query'",
        "    google: 'tls://dns.google:853'",
        "  }",
        "  routing {",
        "    request {",
        "      # qname(geosite: category-ads-all) -> reject",
        "      qname(geosite:cn) -> local",
        "      qname(suffix: corp.example) -> local",
        "      qname(suffix: lan) -> asis",
        "      fallback: remote",
        "    }",
        "    response {",
        "      upstream(remote) && ip(geoip: private) -> backup",
        "      fallback: accept",
        "    }",
        "  }",
        "}",
    ),
).mapValues { (_, lines) -> lines.joinToString("\n") }

internal const val RV_DNS_FILE = "dns.dae"

/** The line of dns.dae's first query statement; the response list's starts [RV_DNS_RESPONSE_LINE]. */
internal const val RV_DNS_FIRST_LINE = 10
internal const val RV_DNS_RESPONSE_LINE = 17
