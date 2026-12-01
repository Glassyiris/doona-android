package dev.doona.android.feature.subscriptions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import dev.doona.android.BuildConfig
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RV_LINK_PLACEHOLDER
import dev.doona.android.designsystem.rv.RV_NO_VALUE
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvBusy
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvFadeThrough
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvLargeTitle
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvProgress
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSize
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.designsystem.rv.RvTextField
import dev.doona.android.designsystem.rv.SEPARATOR
import dev.doona.android.designsystem.rv.rememberRvFormat
import dev.doona.android.designsystem.rv.rememberRvLast
import dev.doona.android.engine.ErrorCode
import dev.doona.android.feature.model.RvSubscription
import dev.doona.android.feature.reasonRes

/**
 * Why an import failed, as the core tells them apart: no answer, not a subscription, over the 8 MiB bound, or the
 * subscription read but not saved ([NotSaved], with the core's code, said through [reasonRes]).
 */
@Immutable
internal sealed interface RvAddFailure {
    data object Unreachable : RvAddFailure

    data object NotSubscription : RvAddFailure

    data object TooLarge : RvAddFailure

    data class NotSaved(val code: ErrorCode) : RvAddFailure
}

/** Where an import stands: being typed, downloading, done with its subscription, or failed. */
@Immutable
internal sealed interface RvAddPhase {
    data object Editing : RvAddPhase

    /** Downloading; a provider that gives no length leaves [fraction] null, and the core reports no byte count at all ([downloadedBytes] null). */
    data class Importing(val downloadedBytes: Long?, val fraction: Float?) : RvAddPhase

    /** [degraded]: honk published the nodes while it runs degraded, which a warning says. */
    data class Done(val sub: RvSubscription, val degraded: Boolean = false) : RvAddPhase

    data class Failed(val failure: RvAddFailure, val providerId: String? = null) : RvAddPhase
}

/**
 * The add page's state: the link and the optional name and User-Agent typed so far, whether the clipboard's description
 * says it holds a link (read from the description only, so Android shows no paste notice until the row is tapped), and
 * the phase. The local network prompt a link on the local network raises at 匯入 is the app's, shown over every page.
 */
@Immutable
internal data class RvAddState(
    val link: String = "",
    val name: String = "",
    val userAgent: String = "",
    val clipboardHasLink: Boolean = true,
    val phase: RvAddPhase = RvAddPhase.Editing,
)

/**
 * 新增訂閱, a pushed page with the large title, which collapses onto the bar as the page scrolls. While nothing is typed and the clipboard holds a link, a row offers it (the content
 * is read only when the row is tapped). Then the link, an optional name and an optional User-Agent (empty for the
 * default, which is its placeholder; a value the core would refuse shows the inline error and holds 匯入), and 匯入.
 * While importing, the fields rest
 * and a card shows the download over the bar; when done, a card says what came in (nodes, format, protocols) and 完成
 * returns; when it fails, the banner gives the reason and 重試, and the fields keep what was typed. [protocols] counts
 * what came in by protocol, most nodes first.
 */
@Composable
internal fun RvSubAdd(
    state: RvAddState,
    onChange: (RvAddState) -> Unit,
    onPaste: () -> Unit,
    onImport: () -> Unit,
    onBack: () -> Unit,
    protocols: List<RvProtocolCount>,
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val phase = state.phase
    // Done fades through from the form, which keeps drawing what it last showed (the download card) while it goes.
    val form = rememberRvLast(state, phase !is RvAddPhase.Done)
    RvScrollPage(
        stringResource(R.string.rv_add_subscription),
        insets,
        onBack = onBack,
        bottomAction = {
            RvFadeThrough(phase is RvAddPhase.Done, "import-done") { done ->
                if (done) {
                    RvPrimaryButton(stringResource(R.string.rv_done), onBack)
                } else {
                    // While it imports, 匯入 is busy where it stands (decision 2026-11-30): no second import is sent.
                    val ready = urlProblem(form.link) == null && rvNameValid(form.name) && rvAgentValid(form.userAgent)
                    RvPrimaryButton(stringResource(R.string.rv_add_import), onImport, enabled = ready, busy = form.phase is RvAddPhase.Importing)
                }
            }
        },
    ) { titleBlock ->
        RvLargeTitle(stringResource(R.string.rv_add_subscription), titleBlock, insets)
        val degraded = (phase as? RvAddPhase.Done)?.takeIf { it.degraded }?.let { degradedNotice(it.sub, onBack) }
        RvGutter(banner = (phase as? RvAddPhase.Failed)?.let { failure(it, onImport) } ?: degraded) {
            RvFadeThrough(phase as? RvAddPhase.Done, "imported", alignment = Alignment.TopStart) { done ->
                if (done != null) Imported(done.sub, protocols) else Form(form, onChange, onPaste)
            }
        }
    }
}

/**
 * The form: the clipboard's row, the fields, and while it imports the download card. The clipboard's row and the card
 * come and go as rows do ([RvItems]), each with the gap beside it, so the fields move instead of jumping.
 */
@Composable
private fun Form(state: RvAddState, onChange: (RvAddState) -> Unit, onPaste: () -> Unit) {
    val phase = state.phase
    val editable = phase !is RvAddPhase.Importing
    Column(Modifier.fillMaxWidth()) {
        RvItems(listOfNotNull(CLIPBOARD.takeIf { state.clipboardHasLink && state.link.isEmpty() }), { CLIPBOARD }) {
            RvCard(Modifier.padding(bottom = RvSpace.cardGap)) { RvRow({ RvIconDisc(R.drawable.rv_sym_content_paste) }, stringResource(R.string.rv_add_clipboard), null, onClick = onPaste) }
        }
        Column(Modifier.padding(top = RvSpace.tight), verticalArrangement = Arrangement.spacedBy(RvSpace.chartGap)) {
            RvTextField(
                state.link,
                { onChange(state.copy(link = it.trim())) },
                stringResource(R.string.rv_add_link),
                placeholder = RV_LINK_PLACEHOLDER,
                // An empty field is not yet wrong; anything else 新增 would refuse says why.
                error = if (urlProblem(state.link) == UrlProblem.Invalid) stringResource(R.string.rv_add_link_invalid) else null,
                enabled = editable,
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            RvTextField(
                state.name,
                { onChange(state.copy(name = it)) },
                stringResource(R.string.rv_add_name),
                error = if (rvNameValid(state.name)) null else stringResource(R.string.rv_sub_name_invalid),
                enabled = editable,
            )
            RvUserAgentField(state.userAgent, { onChange(state.copy(userAgent = it)) }, stringResource(R.string.rv_add_user_agent), editable)
        }
        // One row whatever the download has reached: a new byte count updates the card, it does not bring another.
        RvItems(listOfNotNull(phase as? RvAddPhase.Importing), { PROGRESS }) { Progress(it, Modifier.padding(top = RvSpace.cardGap)) }
    }
}

/** The keys of [Form]'s clipboard row and download card. */
private val CLIPBOARD = Any()
private val PROGRESS = Any()

/** The key of the download card's bar. */
private val BAR = Any()

/**
 * The download so far over the bar: a 52 dp row, then the bar on the card's padding. With no length there is no bar to
 * fill: the row carries the busy bar in its trailing slot, as 訂閱's row does while it updates, so a frame of it cannot
 * be read as a share. With no byte count the second line stays and shows a dash in its place.
 */
@Composable
private fun Progress(phase: RvAddPhase.Importing, modifier: Modifier = Modifier) {
    val format = rememberRvFormat()
    // honk-gap:sub-import-progress
    val bar = Modifier.padding(start = RvSpace.rowPadding, end = RvSpace.rowPadding, bottom = RvSpace.rowPadding)
    val busy: (@Composable () -> Unit)? = if (phase.fraction == null) ({ RvBusy(Modifier.width(RvSize.busy)) }) else null
    RvCard(modifier) {
        RvRow(
            { RvIconDisc(R.drawable.rv_stats_ic_sync) },
            stringResource(R.string.rv_add_importing),
            stringResource(R.string.rv_add_downloaded, phase.downloadedBytes?.let { format.bytes(it).toString() } ?: RV_NO_VALUE),
            trailing = busy,
        )
        // The bar grows in under the row once the download's length is known, rather than popping in.
        RvItems(listOfNotNull(phase.fraction), { BAR }) { RvProgress(it, bar) }
    }
}

/** A protocol and how many nodes of what came in speak it. */
@Immutable
internal data class RvProtocolCount(val protocol: String, val nodes: Int)

/**
 * What came in: the subscription with its node count and the format found, then a stat row per protocol in the order
 * given, as Revolut's Key stats.
 */
@Composable
private fun Imported(sub: RvSubscription, protocols: List<RvProtocolCount>) {
    RvCard {
        RvRow(
            { RvIconDisc(R.drawable.rv_nodes_ic_check_circle, color = Rv.colors.done) },
            stringResource(R.string.rv_add_done, sub.name),
            pluralStringResource(R.plurals.rv_nodes_nodes, sub.nodes, sub.nodes) + sub.format?.let { SEPARATOR + stringResource(it.label) }.orEmpty(),
            titleKeepWords = false,
        )
        protocols.forEach { (protocol, count) -> RvStatRow(protocol, pluralStringResource(R.plurals.rv_nodes_nodes, count, count)) }
    }
}

/** A subscription added while honk runs degraded, a warning over what came in, as 訂閱's banner says it; 完成 returns. */
@Composable
private fun degradedNotice(sub: RvSubscription, onBack: () -> Unit) = RvNotice(
    RvNoticeKind.Warning,
    stringResource(R.string.rv_sub_degraded_title, sub.name),
    stringResource(ErrorCode.PublicationDegraded.reasonRes()),
    stringResource(R.string.rv_done),
    onBack,
    titleKeepWords = false,
)

/** A failed import, an error, over the form: why, and 重試 importing again. */
@Composable
private fun failure(phase: RvAddPhase.Failed, onRetry: () -> Unit): RvNotice {
    val reason = when (val failure = phase.failure) {
        RvAddFailure.Unreachable -> stringResource(R.string.rv_add_unreachable)

        RvAddFailure.NotSubscription -> stringResource(R.string.rv_add_not_subscription_reason)

        RvAddFailure.TooLarge -> stringResource(R.string.rv_add_too_large, rememberRvFormat().mebibytes(BuildConfig.SUBSCRIPTION_MAX_BODY_BYTES).unbroken())

        is RvAddFailure.NotSaved -> when (failure.code) {
            ErrorCode.LocalNetwork -> stringResource(R.string.rv_lan_denied_title)
            ErrorCode.Conflict -> stringResource(R.string.rv_add_conflict)
            else -> stringResource(failure.code.reasonRes())
        }
    }
    val title = if (phase.providerId == null) R.string.rv_add_failed else R.string.rv_add_first_refresh_failed
    return RvNotice(RvNoticeKind.Error, stringResource(title), reason, stringResource(R.string.rv_retry), onRetry)
}
