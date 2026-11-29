package dev.doona.android.feature.perapp

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvAppDisc
import dev.doona.android.designsystem.rv.RvBannerSlot
import dev.doona.android.designsystem.rv.RvBusy
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvEmptyCaption
import dev.doona.android.designsystem.rv.RvFadeThrough
import dev.doona.android.designsystem.rv.RvFieldMessage
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvLargeTitle
import dev.doona.android.designsystem.rv.RvMotion
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvNoticeKind
import dev.doona.android.designsystem.rv.RvPart
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvRadioRow
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSearchField
import dev.doona.android.designsystem.rv.RvSearchSlot
import dev.doona.android.designsystem.rv.RvSettingsCard
import dev.doona.android.designsystem.rv.RvSize
import dev.doona.android.designsystem.rv.RvSkeletonCard
import dev.doona.android.designsystem.rv.RvSkeletonFade
import dev.doona.android.designsystem.rv.RvSkeletonRow
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvSwitchRow
import dev.doona.android.designsystem.rv.rvSkeletonRowsToFill
import dev.doona.android.feature.FailureFix
import dev.doona.android.feature.model.RvAppPolicy

/**
 * What the 依 App page does: pick a policy, check an app, search, save, read the apps again, and mend a tunnel that did
 * not come back after a save: reconnect, add a subscription, leave the notice for the list, check for an update, or
 * open the VPN settings.
 */
internal class RvPerAppActions(
    val policy: (RvAppPolicy) -> Unit,
    val toggle: (String, Boolean) -> Unit,
    val query: (String) -> Unit,
    val save: () -> Unit,
    val reconnect: () -> Unit,
    val addSubscription: () -> Unit,
    val editList: () -> Unit,
    val reload: () -> Unit,
    val checkUpdate: () -> Unit,
    val vpnSettings: () -> Unit,
)

/**
 * 依 App, a page of 設定, in DNS's language: the large title under the back bar, then one card of the three policies as
 * radio rows. Under 只有勾選的 and 勾選的以外 a card lists the phone's apps, each its icon, name and package with a switch,
 * and the search field ([RvSearchField], the node picker's, in [RvSearchSlot]) stands over that card; a search
 * that matches nothing says so in the library's empty caption. 只有勾選的 with nothing checked says what it needs under the policies, as a field says
 * its error ([RvFieldMessage]), and cannot be saved. 儲存 floats at the foot, enabled only when the edits can be saved, since a save rebuilds
 * the tunnel. A save under way, a failed one and a tunnel that would not come back after one show at the top: a busy
 * row, or the library's notice card with 重試. While the apps are read, their card is a skeleton of app rows, and the
 * apps fade in over it in place. Apps the phone would not list leave the search and the list out: the notice says so.
 */
@Composable
internal fun RvPerAppScreen(state: RvPerAppState, actions: RvPerAppActions, onBack: () -> Unit) =
    RvPerAppScreen(state, actions, onBack, { s, a -> RvPerAppPolicyCard(s, a) }, { app, checked, onToggle -> SwitchRow(app, checked, onToggle) })

/**
 * The page with its [policies] and each [app] row (checked or not, and what toggles it) drawn by the caller: the app
 * passes the policies' card and a switch per app; the samples the owner did not pick draw others (debug).
 */
@Composable
internal fun RvPerAppScreen(
    state: RvPerAppState,
    actions: RvPerAppActions,
    onBack: () -> Unit,
    policies: @Composable (RvPerAppState, RvPerAppActions) -> Unit,
    app: @Composable (RvApp, Boolean, (Boolean) -> Unit) -> Unit,
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(R.string.rv_settings_per_app)
    val listed = state.edited.policy != RvAppPolicy.All
    val hint = stringResource(R.string.perapp_search)
    RvScrollPage(
        title,
        insets,
        onBack = onBack,
        bottomAction = { RvPrimaryButton(stringResource(R.string.perapp_save), actions.save, enabled = state.canSave) },
    ) { titleBlock ->
        RvLargeTitle(title, titleBlock, insets)
        RvBannerSlot(failure(state, actions))
        Column(Modifier.fillMaxWidth().padding(horizontal = RvSpace.gutter)) {
            // A save under way comes and goes as a row does, with the gap under it, so the policies move instead of jumping.
            RvItems(listOfNotNull(SAVING.takeIf { state.save == RvSave.Saving }), { SAVING }) {
                RvCard(Modifier.padding(bottom = RvSpace.cardGap)) { BusyRow(stringResource(R.string.rv_perapp_saving)) }
            }
            // The policies and the error under them are one block of the column, as a field and its message are.
            Column(Modifier.testTag(RvPart.BLOCK)) {
                policies(state, actions)
                if (state.asksForApp) RvFieldMessage(stringResource(R.string.rv_perapp_needs_app))
            }
            // The search and the apps fold open under a policy that lists them and fold away under 全部, as a node group
            // does; the field keeps its query and focus while the policy changes between the two that list.
            val motion = Rv.motion
            val fold = motion.tween<Float>(RvMotion.MOVE_MS)
            val size = motion.tween<IntSize>(RvMotion.MOVE_MS)
            AnimatedVisibility(listed && !state.unread, enter = fadeIn(fold) + expandVertically(size), exit = fadeOut(fold) + shrinkVertically(size)) {
                Column {
                    RvSearchSlot { RvSearchField(null, state.query, actions.query, it, hint = hint) }
                    Apps(state, actions, app)
                }
            }
        }
    }
}

/** The three policies as radio rows in a card. */
@Composable
internal fun RvPerAppPolicyCard(state: RvPerAppState, actions: RvPerAppActions) {
    RvSettingsCard {
        RvAppPolicy.entries.forEach { RvRadioRow(null, stringResource(it.label), it == state.edited.policy, onSelect = { actions.policy(it) }) }
    }
}

/**
 * A failed save, one stored whose tunnel would not come back, or apps the phone would not list: errors, with 重試 saving
 * or reading again. The rebuild's action is what can mend its cause ([FailureFix]; owner, q-startfail, 2026-11-24):
 * 重試 reconnects only where a second try may get past it. The read's notice has a title and 重試 and no reason line:
 * the title says all there is.
 */
@Composable
private fun failure(state: RvPerAppState, actions: RvPerAppActions): RvNotice? = when {
    state.save == RvSave.Saving -> null
    state.save == RvSave.Failed -> notice(R.string.rv_perapp_save_failed, R.string.perapp_save_failed_reason, R.string.rv_retry, actions.save)
    state.rebuildFailed -> notice(R.string.rv_perapp_rebuild_failed, state.rebuildReason, state.rebuildFix.label, actions.fix(state.rebuildFix))
    state.readFailed -> notice(R.string.perapp_read_failed, null, R.string.rv_retry, actions.reload)
    else -> null
}

/** The library's error notice; one with no [reason] is its title alone. */
@Composable
private fun notice(@StringRes title: Int, @StringRes reason: Int?, @StringRes action: Int, onAction: () -> Unit) =
    RvNotice(RvNoticeKind.Error, stringResource(title), reason?.let { stringResource(it) }, stringResource(action), onAction)

/** What [fix] runs. */
private fun RvPerAppActions.fix(fix: FailureFix): () -> Unit = when (fix) {
    FailureFix.Retry -> reconnect
    FailureFix.AddSubscription -> addSubscription
    FailureFix.EditList -> editList
    FailureFix.CheckUpdate -> checkUpdate
    FailureFix.VpnSettings -> vpnSettings
}

/**
 * The apps, or the empty caption when the search matches none or the phone has no app to launch. While they are read,
 * a skeleton of their rows, which a screen reader reads as the apps loading. The skeleton's card runs past the window's
 * foot as the list does ([rvSkeletonRowsToFill]); its rows stop above 儲存's room, as the list's last row clears it
 * ([LocalRvContentFloor]).
 */
@Composable
private fun Apps(state: RvPerAppState, actions: RvPerAppActions, app: @Composable (RvApp, Boolean, (Boolean) -> Unit) -> Unit) {
    val loading = stringResource(R.string.rv_perapp_loading)
    val rows = rvSkeletonRowsToFill()
    RvSkeletonFade(state.installed == null, { RvSkeletonCard(description = loading) { repeat(rows) { RvSkeletonRow(it) } } }) {
        val shown = state.shown
        // The list fades through to an empty caption and back by kind alone: a search that still matches keeps the card
        // and its rows (and their icons), and the list going keeps drawing the last apps it showed. A plain holder, since
        // only apps to show change it.
        val last = remember { arrayOf(shown) }
        if (shown.isNotEmpty()) last[0] = shown
        val listed = last[0]
        val kind = when {
            state.installed.isNullOrEmpty() -> AppsShown.None
            shown.isEmpty() -> AppsShown.NoMatch
            else -> AppsShown.Some
        }
        RvFadeThrough(kind, "apps", alignment = Alignment.TopStart) {
            when (it) {
                AppsShown.None -> RvEmptyCaption(stringResource(R.string.perapp_no_apps), stringResource(R.string.perapp_no_apps_line))
                AppsShown.NoMatch -> RvEmptyCaption(stringResource(R.string.perapp_no_match), stringResource(R.string.rv_conn_none_line))
                AppsShown.Some -> RvCard { listed.forEach { key(it.packageName) { app(it, it.packageName in state.edited.packages) { on -> actions.toggle(it.packageName, on) } } } }
            }
        }
    }
}

/** What [Apps] shows once read: no app to list, none the search matches, or some. */
private enum class AppsShown { None, NoMatch, Some }

/** The key of the save's busy card. */
private val SAVING = Any()

/**
 * One app: its own icon (the fallback glyph when the phone does not have it), its name over its package, and a switch
 * that is the checkbox of the list; the whole row toggles it, as a switch row of 設定.
 */
@Composable
private fun SwitchRow(app: RvApp, checked: Boolean, onToggle: (Boolean) -> Unit) {
    RvSwitchRow({ RvAppDisc(app.packageName) }, app.label, checked, app.packageName, titleKeepWords = false, subtitleKeepWords = false, onChange = onToggle)
}

/** Something under way: the sync glyph's disc and the busy bar where a row's end stands, as an export under way. */
@Composable
private fun BusyRow(label: String) {
    RvRow({ RvIconDisc(R.drawable.rv_stats_ic_sync) }, label, null) { RvBusy(Modifier.width(RvSize.busy)) }
}
