package dev.doona.android.vpn

import dev.doona.android.honk.NativeResponse
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Modifier

class JniDescriptorsTest {
    @Test
    fun embeddedSurfaceUsesTheReviewedInstanceDescriptors() {
        val string = String::class.java
        val int = Integer.TYPE
        val void = Void.TYPE
        val native = NativeCore::class.java.declaredMethods.filter { Modifier.isNative(it.modifiers) && !Modifier.isStatic(it.modifiers) }
        val descriptors = native.associate { it.name to (it.parameterTypes.toList() to it.returnType) }
        assertEquals(
            mapOf(
                "open" to (listOf(string, string, int, string) to string),
                "api" to (listOf(string, string, string, Map::class.java) to NativeResponse::class.java),
                "start" to (listOf(int, int, string, SocketProtector::class.java) to void),
                "stop" to (emptyList<Class<*>>() to void),
                "networkChanged" to (listOf(string) to void),
                "sampleTraffic" to (listOf(java.lang.Boolean.TYPE) to void),
                "awaitTunnelFailure" to (listOf(java.lang.Long.TYPE) to string),
            ),
            descriptors,
        )
        NativeResponse::class.java.getConstructor(int, string)
        assertEquals(java.lang.Boolean.TYPE, SocketProtector::class.java.getMethod("protect", int).returnType)
    }
}
