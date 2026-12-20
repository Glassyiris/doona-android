package dev.doona.android.vpn

/**
 * Keeps one of honk's outgoing sockets off the VPN (`VpnService.protect`), and for [PURPOSE_APP_DIRECT] binds it
 * to the underlying physical network first (`Network.bindSocket` before `VpnService.protect`). honk calls it from its
 * own threads for every socket it opens to the outside, and refuses the dial when it returns false.
 */
fun interface SocketProtector {
    fun protectFor(fd: Int, purpose: Int): Boolean

    companion object {
        const val PURPOSE_PROXY_OR_CONTROL = 0
        const val PURPOSE_RULE_DIRECT = 1
        const val PURPOSE_APP_DIRECT = 2
    }
}
