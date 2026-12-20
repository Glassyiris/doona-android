# Release shrinking (ARCH D22). R8 reads the consumer rules of the libraries too; these keep what only this app
# reaches by name.

# The JNI entry points are bound by name from the native library.
-keepclasseswithmembernames class dev.doona.android.vpn.NativeCore {
    native <methods>;
}

# The core builds NativeResponse and NativeEvent and calls SocketProtector.protectFor, ConnectionOwners.owner and
# HostResolver.resolve by name and JNI descriptor.
-keep class dev.doona.android.honk.NativeResponse {
    <init>(int, java.lang.String, long);
}
-keep class dev.doona.android.honk.NativeEvent {
    <init>(java.lang.String, java.lang.String, java.lang.String);
}
-keep interface dev.doona.android.vpn.SocketProtector {
    boolean protectFor(int, int);
}
-keepclassmembers class * implements dev.doona.android.vpn.SocketProtector {
    boolean protectFor(int, int);
}
-keep interface dev.doona.android.vpn.ConnectionOwners {
    int owner(int, byte[], int, byte[], int);
}
-keepclassmembers class * implements dev.doona.android.vpn.ConnectionOwners {
    int owner(int, byte[], int, byte[], int);
}
-keep interface dev.doona.android.vpn.HostResolver {
    byte[][] resolve(java.lang.String);
}
-keepclassmembers class * implements dev.doona.android.vpn.HostResolver {
    byte[][] resolve(java.lang.String);
}

# NavKeySerializer restores concrete keys with Class.forName. Kotlin serialization's consumer rules keep
# the serializer lookup members.
-keep,allowoptimization @kotlinx.serialization.Serializable class dev.doona.android.** implements androidx.navigation3.runtime.NavKey

# Crash files (report/CrashCapture.kt) keep only the app's own frames, picked by package, as `class.method:line`:
# the package names and line numbers stay, so a release build's frames are found and retrace with the mapping.
-keeppackagenames dev.doona.android.**
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
