package dev.doona.android.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import dev.doona.android.app.DoonaTestApplication
import dev.doona.android.data.network.UnderlyingNetworkHolder
import dev.doona.android.data.settings.PerAppSettings
import dev.doona.android.engine.NetworkState
import dev.doona.android.honk.FakeHonk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowVpnService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@Implements(VpnService::class)
class TestVpnPolicy : ShadowVpnService() {
    var alwaysOn = false
    var lockdown = false

    @Implementation
    fun isLockdownEnabled() = lockdown

    @Implementation
    fun isAlwaysOn() = alwaysOn
}

@Implements(VpnService.Builder::class)
class TestVpnBuilder {
    @RealObject
    private lateinit var builder: VpnService.Builder

    @Implementation
    fun addDisallowedApplication(packageName: String): VpnService.Builder = builder

    @Implementation
    fun addAllowedApplication(packageName: String): VpnService.Builder = builder

    @Implementation
    fun establish(): ParcelFileDescriptor? {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as? TestVpnApplication
        app?.let { it.establishCalls++ }
        if (VpnService.prepare(context) != null) return null
        val (input, output) = ParcelFileDescriptor.createPipe()
        output.close()
        return input.also { app?.lastTun = it }
    }
}

class TestVpnApplication : DoonaTestApplication() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val foregroundFlow = MutableStateFlow(false)
    val debugCapture = AtomicBoolean(false)
    val underlyingRef = AtomicReference<Network?>(null)
    internal val core = FakeCore()
    internal val honk = FakeHonk()
    val lane = Dispatchers.IO.limitedParallelism(1)
    var establishCalls = 0
    var lastTun: ParcelFileDescriptor? = null

    override fun createEngine(): ServiceEngine {
        val io = Dispatchers.IO
        val opener = CoreOpener(core, { noBackupFilesDir }, io, testHonkFiles())
        val perApp = PerAppSettings.create(this)
        val controller = TunnelController(core, opener, { perApp.perApp.first() }, scope, killProcess = {}, endDebugCapture = {}, expireDebugCapture = { null })
        return ServiceEngine(
            core,
            opener,
            controller,
            perApp,
            MutableStateFlow(NetworkState()),
            { DoonaVpnService.start(this, it) },
            { honk },
            { NoNotices },
            io,
            scope,
            foreground = foregroundFlow,
            hasConsent = { VpnService.prepare(this) == null },
            debugCaptureActive = { debugCapture.get() },
            underlyingNetwork = UnderlyingNetworkHolder(underlyingRef::get),
        ).also { it.launch(lane, getSystemService(ConnectivityManager::class.java)) }
    }
}
