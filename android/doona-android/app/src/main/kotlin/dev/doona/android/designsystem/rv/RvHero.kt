package dev.doona.android.designsystem.rv

/**
 * Whether 活動's hero swipes (brief rv-gestures H1): H0 it shows the traffic only (the default); H1 a horizontal swipe,
 * or the dots under it, turns it between 全部流量 and 主節點, the same caption, figure and sub line filled with the main node.
 */
internal enum class RvHeroSwipe(val code: String) { Off("H0"), On("H1") }
