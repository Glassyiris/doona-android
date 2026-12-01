package dev.doona.android.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.errorCode
import dev.doona.android.feature.model.RvDnsUpstream
import dev.doona.android.feature.policies.HonkUpstream
import dev.doona.android.feature.policies.dnsShown
import dev.doona.android.feature.policies.readDns
import dev.doona.android.feature.policies.upstreamReaddressed
import dev.doona.android.honk.NativeApi
import dev.doona.android.honk.NativeConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress

/**
 * The DNS page: the server honk asks most queries ([servers]: its `host[:port]`, IPv6 as `[addr]:port`; empty when the
 * request fallback names none), and the 自訂 sheet while [customOpen], with the [customText] typed in it and, once a
 * save failed, why ([customError]).
 */
internal data class DnsUiState(
    val servers: List<String>,
    val customOpen: Boolean = false,
    val customText: String = "",
    val customError: ErrorCode? = null,
    val presetFailure: Pair<RvDnsUpstream, ErrorCode>? = null,
)

/**
 * DNS: the server honk's DNS request fallback names, read from honk's config and DNS rules on [io]. A preset or the
 * address typed in 自訂 becomes that server's address in the file that declares it; honk checks the file before it
 * takes it.
 */
internal class DnsViewModel(private val api: NativeApi, private val io: CoroutineDispatcher = Dispatchers.IO) : ViewModel() {
    private val state = MutableStateFlow<DnsUiState?>(null)
    private var fallback: HonkUpstream? = null

    /** Null until honk has answered; honk that cannot answer leaves no server chosen. */
    val uiState: StateFlow<DnsUiState?> = state.asStateFlow()

    init {
        viewModelScope.launch { reload() }
    }

    fun select(preset: RvDnsUpstream) {
        state.update { it?.copy(presetFailure = null) }
        viewModelScope.launch {
            try {
                save(PRESETS.getValue(preset))
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reload()
                state.update { it?.copy(presetFailure = preset to e.errorCode()) }
            }
        }
    }

    /** Opens 自訂 on the server honk asks now, as typed: a plain one without the default port or IPv6's brackets. */
    fun openCustom() = state.update { current ->
        current?.copy(customOpen = true, customText = fallback?.let { typed(it.address) }.orEmpty(), customError = null)
    }

    fun editCustom(text: String) = state.update { it?.copy(customText = text, customError = null) }

    fun dismissCustom() = state.update { it?.copy(customOpen = false) }

    fun saveCustom() {
        val typed = state.value?.customText ?: return
        viewModelScope.launch {
            runCatching { save(honkAddress(typed.trim()) ?: throw EngineException(ErrorCode.InvalidArgument)) }
                .onSuccess {
                    state.update { it?.copy(customOpen = false, presetFailure = null) }
                    reload()
                }
                .onFailure { e -> state.update { it?.copy(customError = e.errorCode()) } }
        }
    }

    private suspend fun save(address: String) {
        val upstream = fallback ?: throw EngineException(ErrorCode.InvalidArgument)
        withContext(io) { NativeConfig(api).replace(upstream.source, upstreamReaddressed(upstream, address)) }
    }

    private suspend fun reload() {
        fallback = try {
            withContext(io) { readDns(api) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val servers = listOfNotNull(fallback?.let { dnsShown(it.address) })
        state.update { it?.copy(servers = servers) ?: DnsUiState(servers) }
    }

    companion object {
        /** The DNS-over-HTTPS address each preset writes, the form doona's templates use. */
        private val PRESETS = mapOf(
            RvDnsUpstream.Cloudflare to "https://1.1.1.1/dns-query?tls_server_name=cloudflare-dns.com",
            RvDnsUpstream.Google to "https://8.8.8.8/dns-query?tls_server_name=dns.google",
            RvDnsUpstream.Quad9 to "https://9.9.9.9/dns-query?tls_server_name=dns.quad9.net",
            RvDnsUpstream.AliDns to "https://223.5.5.5/dns-query?tls_server_name=dns.alidns.com",
        )

        private val DNS_SCHEMES = setOf("udp", "tcp", "tcp+udp", "tls", "https", "h3", "quic")
        private val BRACKETED = Regex("""\[([^\]]+)](?::(\d{1,5}))?""")
        private val HOST_PORT = Regex("""([^:\[\]\s/]+)(?::(\d{1,5}))?""")
        private const val OCTET = """(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)"""
        private val IPV4 = Regex("""$OCTET(?:\.$OCTET){3}""")
        private val HEX_GROUP = Regex("""[0-9A-Fa-f]{1,4}""")
        private val HOST_NAME = Regex("""(?:[A-Za-z0-9-]+\.)*[A-Za-z][A-Za-z0-9-]*\.?""")

        /**
         * [typed] as honk's DNS endpoint parser takes it, in the form a DNS server is written; 新增伺服器 and 自訂 both
         * check with it. A URL in one of honk's schemes (`DnsProtocol`, and `tcp+udp`) stays as it is when its host is
         * an IPv4 address, an IPv6 one in brackets or a host name; one IP address with an optional port (`1.1.1.1`,
         * `1.1.1.1:5353`, `2606:4700:4700::1111`, `[2606:4700:4700::1111]:53`) becomes plain DNS, on port 53 unless
         * given. Null for anything else: an IPv6 zone id (`fe80::1%wlan0`), a link-local address or an unclosed bracket.
         */
        internal fun honkAddress(typed: String): String? {
            if ("://" in typed) {
                val rest = typed.substringAfter("://")
                val host = rest.substringBefore('/').substringBefore('?')
                val known = typed.substringBefore("://").lowercase() in DNS_SCHEMES && rest.none { it.isWhitespace() }
                return typed.takeIf { known && hostPort(host, names = true) != null }
            }
            val (host, port) = hostPort(typed, names = false) ?: return null
            val number = port.ifEmpty { "$DNS_PORT" }
            return if (':' in host) "udp://[$host]:$number" else "udp://$host:$number"
        }

        /** [authority]'s host and port ("" for none): an IP address, IPv6 bare or in brackets, or with [names] a host name. */
        private fun hostPort(authority: String, names: Boolean): Pair<String, String>? {
            val match = BRACKETED.matchEntire(authority)?.takeIf { ':' in it.groupValues[1] } ?: HOST_PORT.matchEntire(authority)
            val host = match?.groupValues?.get(1) ?: authority
            val port = match?.groupValues?.get(2).orEmpty()
            if (port.isNotEmpty() && port.toInt() !in 1..65535) return null
            val literal = if (':' in host) ipv6(host) else IPV4.matches(host)
            if (!literal) return (host to port).takeIf { names && ':' !in host && HOST_NAME.matches(host) }
            // A literal: getByName parses it and asks no resolver.
            val ip = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return null
            return (host to port).takeIf { !ip.isLinkLocalAddress }
        }

        /** Whether [text] is an IPv6 address written out: eight groups, or fewer around one `::`, the last two maybe as IPv4. */
        private fun ipv6(text: String): Boolean {
            val halves = text.split("::")
            if (halves.size > 2) return false
            val groups = halves.filter { it.isNotEmpty() }.flatMap { it.split(':') }
            val v4 = groups.lastOrNull()?.let(IPV4::matches) == true
            val hex = if (v4) groups.dropLast(1) else groups
            val width = hex.size + if (v4) 2 else 0
            return hex.all(HEX_GROUP::matches) && if (halves.size == 2) width <= 7 else width == 8
        }

        /** An address as the user types it: a plain DNS one without its scheme, default port or IPv6's brackets. */
        private fun typed(address: String): String {
            if (!address.startsWith("udp://")) return address
            return address.removePrefix("udp://").removeSuffix(":$DNS_PORT").removeSurrounding("[", "]")
        }

        fun factory(api: NativeApi): ViewModelProvider.Factory = viewModelFactory {
            initializer { DnsViewModel(api) }
        }
    }
}
