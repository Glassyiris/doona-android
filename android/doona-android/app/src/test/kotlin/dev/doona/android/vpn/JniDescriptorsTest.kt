package dev.doona.android.vpn

import dev.doona.android.honk.NativeResponse
import org.junit.Assert.assertEquals
import org.junit.Test

/** The core looks these members up by name and JNI descriptor, so a changed type fails only on a device. */
class JniDescriptorsTest {
    @Test
    fun nativeResponseIsBuiltFromAnIntAStringAndALong() {
        // "(ILjava/lang/String;J)V"
        NativeResponse::class.java.getConstructor(Int::class.javaPrimitiveType, String::class.java, Long::class.javaPrimitiveType)
    }

    @Test
    fun apiTakesThreeStringsAndAMapAndReturnsANativeResponse() {
        val string = String::class.java
        val api = NativeCore::class.java.getDeclaredMethod("api", string, string, string, Map::class.java)
        assertEquals(NativeResponse::class.java, api.returnType)
    }

    @Test
    fun protectForTakesTwoIntsAndReturnsABoolean() {
        // "(II)Z"
        val int = Int::class.javaPrimitiveType
        val protect = SocketProtector::class.java.getMethod("protectFor", int, int)
        assertEquals(Boolean::class.javaPrimitiveType, protect.returnType)
    }

    @Test
    fun ownerTakesProtocolAndBinaryEndpointsAndReturnsAnInt() {
        // "(I[BI[BI)I"
        val int = Int::class.javaPrimitiveType
        val bytes = ByteArray::class.java
        val owner = ConnectionOwners::class.java.getMethod("owner", int, bytes, int, bytes, int)
        assertEquals(int, owner.returnType)
    }

    @Test
    fun hostResolverTakesAStringAndReturnsByteArrays() {
        // "(Ljava/lang/String;)[[B"
        val resolve = HostResolver::class.java.getMethod("resolve", String::class.java)
        assertEquals(Array<ByteArray>::class.java, resolve.returnType)
    }

    @Test
    fun theTunnelExportsTakeAndReturnWhatHonksSymbolsDeclare() {
        val string = String::class.java
        val int = Int::class.javaPrimitiveType
        val boolean = Boolean::class.javaPrimitiveType
        val long = Long::class.javaPrimitiveType
        val core = NativeCore::class.java
        // "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;ILdev/doona/android/vpn/HostResolver;)Ljava/lang/String;"
        assertEquals(string, core.getDeclaredMethod("open", string, string, string, int, HostResolver::class.java).returnType)
        // "()Ljava/lang/String;"
        assertEquals(string, core.getDeclaredMethod("state").returnType)
        // "(IILjava/lang/String;ZLdev/doona/android/vpn/SocketProtector;Ldev/doona/android/vpn/ConnectionOwners;Ldev/doona/android/vpn/HostResolver;Ljava/lang/String;)Ljava/lang/String;"
        assertEquals(
            string,
            core.getDeclaredMethod(
                "startTunnel",
                int,
                int,
                string,
                boolean,
                SocketProtector::class.java,
                ConnectionOwners::class.java,
                HostResolver::class.java,
                string,
            ).returnType,
        )
        // "(I[IZ)J"
        assertEquals(long, core.getDeclaredMethod("replaceAppRoutingPolicy", int, IntArray::class.java, boolean).returnType)
        // "()Ljava/lang/String;"
        assertEquals(string, core.getDeclaredMethod("stopTunnel").returnType)
        assertEquals(string, core.getDeclaredMethod("tunnelExit").returnType)
        assertEquals(Void.TYPE, core.getDeclaredMethod("sampleTraffic", boolean).returnType)
        assertEquals(string, core.getDeclaredMethod("awaitTunnelFailure", long).returnType)
        // "(Ljava/lang/String;)V"
        assertEquals(Void.TYPE, core.getDeclaredMethod("networkChanged", string).returnType)
    }

    @Test
    fun validGeoAssetTakesAStringAndReturnsABoolean() {
        val method = NativeCore::class.java.getDeclaredMethod("validGeoAsset", String::class.java)
        assertEquals(Boolean::class.javaPrimitiveType, method.returnType)
        assertEquals(false, java.lang.reflect.Modifier.isStatic(method.modifiers))
    }

    @Test
    fun theExportsAreNativeMembersOfNativeCore() {
        val names = NativeCore::class.java.declaredMethods.filter { java.lang.reflect.Modifier.isNative(it.modifiers) }.map { it.name }.toSet()
        assertEquals(
            setOf(
                "open",
                "state",
                "startTunnel",
                "replaceAppRoutingPolicy",
                "stopTunnel",
                "tunnelExit",
                "networkChanged",
                "api",
                "awaitTunnelFailure",
                "sampleTraffic",
                "streamOpen",
                "streamNext",
                "streamClose",
                "validGeoAsset",
                "daeHttpOriginsJson",
            ),
            names,
        )
    }
}
