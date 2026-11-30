package dev.doona.android.feature.settings

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvConfirmSheet
import dev.doona.android.designsystem.rv.RvFieldStack
import dev.doona.android.designsystem.rv.RvGlassButton
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvLargeTitle
import dev.doona.android.designsystem.rv.RvListEdit
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvRowRemove
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSettingsAddRow
import dev.doona.android.designsystem.rv.RvSettingsNavRow
import dev.doona.android.designsystem.rv.RvSkeletonCard
import dev.doona.android.designsystem.rv.RvSkeletonFade
import dev.doona.android.designsystem.rv.RvSkeletonRow
import dev.doona.android.designsystem.rv.RvTextField
import dev.doona.android.feature.model.RvDnsServer

/**
 * DNS 伺服器 (config plan row 17; owner 2026-11-26 13:53, q-dns-servers: its own page from 設定 › DNS): the servers dns.dae declares in `dns.upstream`, in file
 * order, each its name over its address, or honk's built-in server while none does, which is not [removable]; a tap
 * opens it ([onOpen]). With [edit] each removable server ends with the remove
 * control and 新增伺服器 ends the card; 新增伺服器 opens [adding], whose 新增 hands [onCreate] the server. A removal asks first; a server a DNS rule still names is refused by the caller through [banner], as a group
 * is. [adding] is the new server's sheet, typed through [onAdding] (null closes it). Before the first read ([servers]
 * null) the title stands over a card of row skeletons, or over the read's failure in [banner] alone; the servers fade
 * in over the skeleton.
 */
@Composable
internal fun RvDnsServersPage(
    servers: List<RvDnsServer>?,
    onBack: () -> Unit,
    onOpen: (RvDnsServer) -> Unit = {},
    removable: Boolean = true,
    edit: RvListEdit? = null,
    banner: RvNotice? = null,
    adding: RvDnsServer? = null,
    onAdding: (RvDnsServer?) -> Unit = {},
    onCreate: (RvDnsServer) -> Unit = {},
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(R.string.rv_config_dns_servers)
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    RvScrollPage(
        title,
        insets,
        onBack = onBack,
    ) { titleBlock ->
        RvLargeTitle(title, titleBlock, insets)
        RvGutter(banner = banner) {
            RvSkeletonFade(servers == null && banner == null, { RvSkeletonCard(description = title) { repeat(SKELETON_ROWS) { RvSkeletonRow(it, chevron = true) } } }) {
                if (servers != null) ServersCard(servers, onOpen, removable, edit, onAdding) { deleting = it }
            }
        }
    }
    // The sheet keeps naming the last server asked about while it falls; a plain holder, since only a new question changes it.
    val asked = remember { arrayOfNulls<String>(1) }
    if (deleting != null) asked[0] = deleting
    RvConfirmSheet(
        visible = deleting != null,
        title = stringResource(R.string.rv_list_delete_title, asked[0].orEmpty()),
        body = stringResource(R.string.rv_dns_server_delete_body),
        confirm = stringResource(R.string.rv_rule_delete_confirm),
        dismiss = stringResource(R.string.rv_rule_delete_cancel),
        onConfirm = {
            deleting?.let { edit?.onRemove(it) }
            deleting = null
        },
        onDismiss = { deleting = null },
        titleKeepWords = false,
        bodyKeepWords = false,
    )
    // A new server named as honk's built-in one replaces it (upstreamAdded), so that row takes no name.
    AddServerSheet(if (removable) servers.orEmpty() else emptyList(), adding, onAdding, onCreate)
}

/** The servers' card: a server added or removed comes or goes as a row, known by its name; then 新增伺服器 with [edit]. */
@Composable
private fun ServersCard(servers: List<RvDnsServer>, onOpen: (RvDnsServer) -> Unit, removable: Boolean, edit: RvListEdit?, onAdding: (RvDnsServer?) -> Unit, onRemove: (String) -> Unit) {
    RvCard {
        RvItems(servers, { it.name }) { server ->
            RvSettingsNavRow(
                server.name,
                R.drawable.rv_sym_dns,
                { onOpen(server) },
                subtitle = server.address,
                subtitleKeepWords = false,
                remove = edit?.takeIf { removable }?.let { RvRowRemove { onRemove(server.name) } },
                removeLabel = stringResource(R.string.rv_list_remove, server.name),
            )
        }
        if (edit != null) RvSettingsAddRow(stringResource(R.string.rv_dns_server_new), { onAdding(RvDnsServer("", "")) }, disc = true)
    }
}

/** The row skeletons a DNS server page waits on: a dns.dae names a server or two. */
private const val SKELETON_ROWS = 2

/**
 * 新增伺服器: the server's name, which DNS rules send to, and its address in honk's form. 新增 takes a name no server
 * has and an address with one of honk's DNS schemes (`DnsProtocol`); each field says what is wrong with it.
 */
@Composable
private fun AddServerSheet(servers: List<RvDnsServer>, adding: RvDnsServer?, onAdding: (RvDnsServer?) -> Unit, onCreate: (RvDnsServer) -> Unit) {
    // The sheet keeps drawing its last form while it falls; visible reads [adding] itself. A plain holder, since only
    // an open sheet changes it.
    val last = remember { arrayOfNulls<RvDnsServer>(1) }
    if (adding != null) last[0] = adding
    val form = adding ?: last[0]
    val name = form?.name?.trim().orEmpty()
    val address = form?.address?.trim().orEmpty()
    val taken = servers.any { it.name == name }
    val badAddress = address.isNotEmpty() && !rvDnsAddressValid(address)
    RvConfirmSheet(
        visible = adding != null,
        title = stringResource(R.string.rv_dns_server_new),
        body = null,
        confirm = stringResource(R.string.rv_list_create),
        dismiss = stringResource(R.string.rv_cancel),
        // From the open form only: the one kept for the fall never acts.
        onConfirm = {
            adding?.let { onCreate(RvDnsServer(it.name.trim(), it.address.trim())) }
            onAdding(null)
        },
        onDismiss = { onAdding(null) },
        confirmEnabled = name.isNotEmpty() && !taken && address.isNotEmpty() && !badAddress,
    ) {
        form?.let { draft -> RvFieldStack { AddServerFields(draft, taken, badAddress, onAdding) } }
    }
}

@Composable
private fun AddServerFields(draft: RvDnsServer, taken: Boolean, badAddress: Boolean, onAdding: (RvDnsServer?) -> Unit) {
    RvTextField(
        draft.name,
        { onAdding(draft.copy(name = it)) },
        label = stringResource(R.string.rv_group_edit_name),
        error = if (taken) stringResource(R.string.rv_dns_server_name_taken) else null,
    )
    RvTextField(
        draft.address,
        { onAdding(draft.copy(address = it)) },
        label = stringResource(R.string.rv_dns_server_address),
        error = if (badAddress) stringResource(R.string.rv_dns_server_address_bad) else null,
    )
}

/** honk's DNS upstream schemes (`DnsProtocol`, and `tcp+udp`), each followed by a host. */
internal fun rvDnsAddressValid(address: String): Boolean {
    val scheme = address.substringBefore("://", missingDelimiterValue = "")
    val rest = address.substringAfter("://", missingDelimiterValue = "")
    return scheme.lowercase() in DNS_SCHEMES && rest.isNotEmpty() && rest.none { it.isWhitespace() }
}

private val DNS_SCHEMES = setOf("udp", "tcp", "tcp+udp", "tls", "https", "h3", "quic")

/**
 * The banner of a group or DNS server the configuration would not lose, an error: [rules] rules still send traffic to
 * it, so nothing changed; 查看規則 opens the rules.
 */
@Composable
internal fun rvDeleteRefusedBanner(name: String, rules: Int, onRules: () -> Unit) = RvNotice(
    RvNoticeKind.Error,
    stringResource(R.string.rv_list_delete_failed_title, name),
    pluralStringResource(R.plurals.rv_list_delete_refused_rules, rules, rules),
    stringResource(R.string.rv_list_delete_refused_action),
    onRules,
    titleKeepWords = false,
)
