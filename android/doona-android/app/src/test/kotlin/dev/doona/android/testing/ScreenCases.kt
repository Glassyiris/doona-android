package dev.doona.android.testing

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.unit.dp

/** Robolectric draws no system bars, so tests give the app the insets of a phone's status bar and gesture bar. */
val StatusBar = 40.dp
val GestureBar = 24.dp
val FrameInsets = WindowInsets(top = StatusBar, bottom = GestureBar)

/** A connected engine with a minute of traffic over the groups the goldens were drawn with: the data every screen test and golden shows. */
fun sampleEngine() = dev.doona.android.engine.fake.rvSampleEngine()
