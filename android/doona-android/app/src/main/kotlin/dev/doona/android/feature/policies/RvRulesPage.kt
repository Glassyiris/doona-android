package dev.doona.android.feature.policies

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.RvAddMenuButton
import dev.doona.android.designsystem.rv.RvCaption
import dev.doona.android.designsystem.rv.RvCard
import dev.doona.android.designsystem.rv.RvCardHeader
import dev.doona.android.designsystem.rv.RvChevron
import dev.doona.android.designsystem.rv.RvConfirmSheet
import dev.doona.android.designsystem.rv.RvFadeThrough
import dev.doona.android.designsystem.rv.RvGlassButton
import dev.doona.android.designsystem.rv.RvGutter
import dev.doona.android.designsystem.rv.RvIconDisc
import dev.doona.android.designsystem.rv.RvItems
import dev.doona.android.designsystem.rv.RvLongPressMenu
import dev.doona.android.designsystem.rv.RvMenu
import dev.doona.android.designsystem.rv.RvMenuItem
import dev.doona.android.designsystem.rv.RvNotice
import dev.doona.android.designsystem.rv.RvPageHeader
import dev.doona.android.designsystem.rv.RvPrimaryButton
import dev.doona.android.designsystem.rv.RvReorderState
import dev.doona.android.designsystem.rv.RvRow
import dev.doona.android.designsystem.rv.RvRowRemove
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSkeletonCard
import dev.doona.android.designsystem.rv.RvSkeletonCards
import dev.doona.android.designsystem.rv.RvSkeletonEnd
import dev.doona.android.designsystem.rv.RvSkeletonRow
import dev.doona.android.designsystem.rv.RvSkeletonText
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvStatRow
import dev.doona.android.designsystem.rv.rememberRvReorderState
import dev.doona.android.designsystem.rv.rvReorder
import dev.doona.android.designsystem.rv.rvReorderViewport
import dev.doona.android.designsystem.rv.rvRowPress
import dev.doona.android.designsystem.rv.rvSkeletonRowsToFill
import dev.doona.android.feature.model.RvPolicyRule
import dev.doona.android.feature.model.RvRuleState

/**
 * What the list of all rules can do: open a rule, turn one off or on and delete one (its long-press menu), reorder, add,
 * apply what is held, drop it, and open the effective config.
 */
internal class RvRulesRoutes(
    val open: (Int) -> (() -> Unit)? = { null },
    val toggle: (Int) -> Unit = {},
    val delete: (Int) -> Unit = {},
    val edit: (Boolean) -> Unit = {},
    val move: (from: Int, to: Int) -> Unit = { _, _ -> },
    val newRule: () -> Unit = {},
    val service: () -> Unit = {},
    val apply: () -> Unit = {},
    val discard: () -> Unit = {},
    val effective: () -> Unit = {},
)

/**
 * All rules (查看全部 on 策略), in the 策略 card's grammar: the large title and, unless reordering, one line on how rules
 * are tried; any rules held for a later 套用, with the button that applies them; every rule in order, each with where
 * it sends and today's bytes, an off or skipped rule saying so; how many are in use, off and skipped, as D34 counts
 * them; and the way to the effective config, which shows what the core compiled. The bar's pencil turns on [editing],
 * for reordering (first match wins, so order matters): a long press lifts a rule to drag it, and 完成 ends it. A rule
 * opens its page; a long press its menu. 刪除 asks in the library's confirm sheet. A [banner] (the source did not parse,
 * or the rules could not be read) stands in [RvGutter]'s slot over the rules a failed reread kept, or in place of the
 * cards when none were kept; the title, the bar and the bottom action stay. While [loading] (the first read) a skeleton
 * of the rules card stands in for the cards, and they fade in over it. [removable] ends every rule but the last with
 * the remove control; new rules come from the bottom 新增 (q-add-primary), or while rules are held from the bar's 更多
 * menu, 新增規則 and 新增服務規則 (owner, q-rule-draft 2026-11-29). While [applying] the held rules, nothing can apply, drop or add them.
 */
@Composable
internal fun RvRulesPage(
    rules: List<RvPolicyRule>,
    pending: List<RvPolicyRule>,
    editing: Boolean,
    onBack: () -> Unit,
    routes: RvRulesRoutes = RvRulesRoutes(),
    banner: RvNotice? = null,
    loading: Boolean = false,
    removable: Boolean = false,
    applying: Boolean = false,
) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(R.string.rv_policy_rules)
    val reorder = stringResource(R.string.rv_rules_reorder)
    val scroll = rememberScrollState()
    // A drop shows the new order at once, until honk's next read replaces it, its write or its refusal; the fallback stays last.
    var shown by remember(rules) { mutableStateOf(rules) }
    val drags = rememberRvReorderState(scroll, (shown.size - 1).coerceAtLeast(0)) { from, to ->
        routes.move(from, to)
        shown = shown.toMutableList().apply { add(to, removeAt(from)) }
    }
    RvScrollPage(
        title,
        insets,
        Modifier.rvReorderViewport(drags),
        onBack = onBack,
        scroll = scroll,
        actions = if (editing) {
            null
        } else {
            { glass ->
                if (pending.isNotEmpty()) {
                    var open by remember { mutableStateOf(false) }
                    Box {
                        RvGlassButton(glass, R.drawable.rv_sym_more_horiz, stringResource(R.string.rv_more), { open = true })
                        RvMenu(
                            open,
                            { open = false },
                            listOf(
                                RvMenuItem(stringResource(R.string.rv_policy_new_rule), R.drawable.rv_sym_edit, enabled = !applying, onClick = routes.newRule),
                                RvMenuItem(stringResource(R.string.rv_service_add), R.drawable.rv_sym_apps, enabled = !applying, onClick = routes.service),
                            ),
                        )
                    }
                }
                RvGlassButton(glass, R.drawable.rv_sym_edit, reorder, { routes.edit(true) })
            }
        },
        bottomAction = { BottomAction(pending.size, editing, routes, applying) },
    ) { titleBlock ->
        val captions: @Composable ColumnScope.() -> Unit = {
            RvCaption(stringResource(R.string.rv_policy_rules_order))
            RvCaption(stringResource(R.string.rv_rule_bytes_since))
        }
        RvPageHeader(title, titleBlock, insets, caption = captions.takeIf { !editing && banner == null })
        RvGutter(banner = banner) {
            // A failed read that kept no rules leaves the banner alone; the skeleton fades out under it as it would into the cards.
            val failed = banner != null && rules.isEmpty()
            RvSkeletonCards(loading && !failed, { RulesSkeleton() }) {
                if (!failed) {
                    Column {
                        // Rules held for 套用 grow their card in over the rules with the gap under it, and shrink it out once applied.
                        RvItems(listOfNotNull(pending.takeIf { it.isNotEmpty() && !editing }), { PENDING }) { held ->
                            Column(Modifier.padding(bottom = RvSpace.cardGap)) { PendingCard(held, routes.discard.takeUnless { applying }) }
                        }
                        RulesCard(shown, routes, removable, drags.takeIf { editing })
                    }
                    if (!editing) {
                        CountsCard(rules)
                        RvCard { RvRow({ RvIconDisc(R.drawable.rv_sym_rule) }, stringResource(R.string.rv_effective_open), null, onClick = routes.effective) { RvChevron() } }
                    }
                }
            }
        }
    }
}

/** The rules card before the first read: a screenful of rule rows, each with its target over its bytes. */
@Composable
private fun RulesSkeleton() {
    val rows = rvSkeletonRowsToFill()
    RvSkeletonCard(description = stringResource(R.string.rv_policy_rules)) {
        repeat(rows) { RvSkeletonRow(it, RvSkeletonText.Words, RvSkeletonEnd.Node) }
    }
}

/** The page's one action: 完成 while reordering, 套用 N 條 while rules are held, else 新增 with its menu of 規則 and 服務規則. */
@Composable
private fun BottomAction(held: Int, editing: Boolean, routes: RvRulesRoutes, applying: Boolean) {
    when {
        editing -> RvPrimaryButton(stringResource(R.string.rv_rules_done), { routes.edit(false) })

        held > 0 -> RvPrimaryButton(pluralStringResource(R.plurals.rv_rules_apply_held, held, held), routes.apply, enabled = !applying)

        // 新增 adds a rule or service rules (owner, q-service-rules 2026-11-26).
        else -> RvAddMenuButton(
            stringResource(R.string.rv_list_create),
            listOf(
                RvMenuItem(stringResource(R.string.rv_rules_add_rule), R.drawable.rv_sym_edit, onClick = routes.newRule),
                RvMenuItem(stringResource(R.string.rv_rules_add_service), R.drawable.rv_sym_apps, onClick = routes.service),
            ),
        )
    }
}

/** Rules written but not applied yet (doona web's pending card): each as it will route, then a row that drops them. */
@Composable
private fun PendingCard(pending: List<RvPolicyRule>, onDiscard: (() -> Unit)?) {
    val held = stringResource(R.string.rv_rules_held)
    RvCard {
        RvCardHeader(stringResource(R.string.rv_rules_pending))
        // Rules have no identity of their own (two can read the same), so a rule more or less swaps the rows as a block.
        RvFadeThrough(pending, "pending", alignment = Alignment.TopCenter, keyOf = { it.size }) { shown -> Column { shown.forEach { RvRuleRow(it, end = held) } } }
        RvRow({ RvIconDisc(R.drawable.rv_sym_delete, destructive = true) }, stringResource(R.string.rv_rules_discard), null, onClick = onDiscard)
    }
}

/**
 * Every rule in order. A tap opens a rule; a long press opens its menu (編輯, 停用 or 啟用, 刪除, which asks first). The
 * last rule only routes the rest, so it has no menu. In edit mode ([drags]) nothing opens and the rows keep their full
 * width; a long press lifts a row to drag it, as 策略's groups move (the last rule stays last).
 */
@Composable
private fun RulesCard(rules: List<RvPolicyRule>, routes: RvRulesRoutes, removable: Boolean, drags: RvReorderState?) {
    var deleting by rememberSaveable { mutableStateOf<Int?>(null) }
    // Rules have no identity of their own (two can read the same, and a row's place moves), so a rule added or removed swaps
    // the rows as a block; a rule changed in place, or its bytes, draws in place.
    RvCard {
        RvFadeThrough(rules, "rules", alignment = Alignment.TopCenter, keyOf = { it.size }) { shown -> RuleRows(shown, routes, removable, drags) { deleting = it } }
    }
    val target = deleting?.let(rules::getOrNull)
    RvConfirmSheet(
        visible = target != null,
        title = stringResource(R.string.rv_rule_delete_title),
        body = stringResource(R.string.rv_rule_delete_body, target?.match?.title().orEmpty()),
        confirm = stringResource(R.string.rv_rule_delete_confirm),
        dismiss = stringResource(R.string.rv_rule_delete_cancel),
        onConfirm = {
            deleting?.let(routes.delete)
            deleting = null
        },
        onDismiss = { deleting = null },
        bodyKeepWords = false,
    )
}

/** [RulesCard]'s rows, in order; [onDelete] asks for the rule at that index. */
@Composable
private fun RuleRows(rules: List<RvPolicyRule>, routes: RvRulesRoutes, removable: Boolean, drags: RvReorderState?, onDelete: (Int) -> Unit) {
    Column {
        rules.forEachIndexed { i, rule ->
            val last = i == rules.lastIndex
            val remove = if (removable) RvRowRemove(if (last) null else ({ onDelete(i) })) else null
            val open = routes.open(i)
            when {
                drags != null -> RvRuleRow(rule, if (last) Modifier else Modifier.rvReorder(drags, i), remove = remove)

                last -> RvRuleRow(rule, if (open == null) Modifier else Modifier.rvRowPress(Role.Button, open), remove = remove)

                else -> {
                    RvLongPressMenu(ruleMenu(rule, open, { routes.toggle(i) }, { onDelete(i) }), open) { RvRuleRow(rule, it, remove = remove) }
                }
            }
        }
    }
}

/** A rule's long-press menu: 編輯, 停用 or 啟用, then 刪除 set apart and marked destructive. */
@Composable
private fun ruleMenu(rule: RvPolicyRule, onEdit: (() -> Unit)?, onToggle: () -> Unit, onDelete: () -> Unit): List<RvMenuItem> {
    val off = rule.state == RvRuleState.Off
    return listOf(
        RvMenuItem(stringResource(R.string.rv_rule_menu_edit), R.drawable.rv_sym_edit, enabled = onEdit != null, onClick = onEdit ?: {}),
        RvMenuItem(stringResource(if (off) R.string.rv_rule_menu_on else R.string.rv_rule_menu_off), R.drawable.rv_sym_block, onClick = onToggle),
        RvMenuItem(stringResource(R.string.rv_rule_menu_delete), R.drawable.rv_sym_delete, destructive = true, separated = true, onClick = onDelete),
    )
}

/** How many rules route, how many the user turned off, and how many the core skips; the note under it says what skipping means. */
@Composable
private fun CountsCard(rules: List<RvPolicyRule>) {
    RvCard {
        RvStatRow(stringResource(R.string.rv_rules_in_use), count(rules, RvRuleState.On))
        RvStatRow(stringResource(R.string.rv_rules_off), count(rules, RvRuleState.Off))
        RvStatRow(stringResource(R.string.rv_rules_skipped), count(rules, RvRuleState.Skipped))
    }
}

@Composable
private fun count(rules: List<RvPolicyRule>, state: RvRuleState): String {
    val n = rules.count { it.state == state }
    return pluralStringResource(R.plurals.rv_rules_count, n, n)
}

/** The held rules' card, the one row of its slot. */
private val PENDING = Any()
