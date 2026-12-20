package dev.doona.android.vpn

/**
 * Resolves a hostname on the active underlying physical network (`Network.getAllByName`), never through the VPN.
 * Returning null or an empty array fails the lookup closed in honk without falling back to system resolvers.
 */
fun interface HostResolver {
    fun resolve(host: String): Array<ByteArray>?
}
