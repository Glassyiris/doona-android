package dev.doona.android.vpn

import android.content.Context

/** A release build takes no override: the tun's MTU is always [TunConfig.MTU]. Debug builds: `src/debug`. */
internal fun Context.tunMtu(): Int = TunConfig.MTU
