package dev.doona.android.feature.policies

import dev.doona.android.engine.Mode
import dev.doona.android.feature.model.RvRouteMode

/** How many rules 策略's card lists: as many as the approved sample's card lists. */
internal const val RV_POLICY_CARD_RULES = 5

internal fun rvRouteMode(mode: Mode): RvRouteMode = when (mode) {
    Mode.Rule -> RvRouteMode.Rule
    Mode.Global -> RvRouteMode.Global
    Mode.Direct -> RvRouteMode.Direct
}

internal fun engineMode(mode: RvRouteMode): Mode = when (mode) {
    RvRouteMode.Rule -> Mode.Rule
    RvRouteMode.Global -> Mode.Global
    RvRouteMode.Direct -> Mode.Direct
}
