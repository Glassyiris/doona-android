package dev.doona.android.vpn

internal object DebugNativeFault {
    init {
        NativeCore.ensureLoaded()
    }

    external fun debugFault()
}
