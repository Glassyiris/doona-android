package dev.doona.android.vpn

import dev.doona.android.honk.NativeResponse
import org.junit.Assert.assertEquals
import org.junit.Test

/** The core looks these members up by name and JNI descriptor, so a changed type fails only on a device. */
class JniDescriptorsTest {
    @Test
    fun nativeResponseIsBuiltFromAnIntAndAString() {
        // "(ILjava/lang/String;)V"
        NativeResponse::class.java.getConstructor(Int::class.javaPrimitiveType, String::class.java)
    }

    @Test
    fun apiTakesThreeStringsAndAMapAndReturnsANativeResponse() {
        val string = String::class.java
        val api = NativeCore::class.java.getDeclaredMethod("api", string, string, string, Map::class.java)
        assertEquals(NativeResponse::class.java, api.returnType)
    }

    @Test
    fun protectTakesAnIntAndReturnsABoolean() {
        // "(I)Z"
        val protect = SocketProtector::class.java.getMethod("protect", Int::class.javaPrimitiveType)
        assertEquals(Boolean::class.javaPrimitiveType, protect.returnType)
    }

    @Test
    fun theTunnelExportsTakeAndReturnWhatHonksSymbolsDeclare() {
        val string = String::class.java
        val int = Int::class.javaPrimitiveType
        val core = NativeCore::class.java
        // "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;"
        assertEquals(string, core.getDeclaredMethod("open", string, string, string, int).returnType)
        // "()Ljava/lang/String;"
        assertEquals(string, core.getDeclaredMethod("state").returnType)
        // "(IILjava/lang/String;Ldev/doona/android/vpn/SocketProtector;)Ljava/lang/String;"
        assertEquals(string, core.getDeclaredMethod("startTunnel", int, int, string, SocketProtector::class.java).returnType)
        // "()Ljava/lang/String;"
        assertEquals(string, core.getDeclaredMethod("stopTunnel").returnType)
        assertEquals(Void.TYPE, core.getDeclaredMethod("sampleTraffic", Boolean::class.javaPrimitiveType).returnType)
        assertEquals(string, core.getDeclaredMethod("awaitTunnelFailure", Long::class.javaPrimitiveType).returnType)
        // "(Ljava/lang/String;)V"
        assertEquals(Void.TYPE, core.getDeclaredMethod("networkChanged", string).returnType)
    }

    @Test
    fun theExportsAreNativeMembersOfNativeCore() {
        val names = NativeCore::class.java.declaredMethods.filter { java.lang.reflect.Modifier.isNative(it.modifiers) }.map { it.name }.toSet()
        assertEquals(setOf("open", "state", "startTunnel", "stopTunnel", "networkChanged", "api", "awaitTunnelFailure", "sampleTraffic"), names)
    }
}
