package dev.doona.android.vpn

import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.net.VpnService
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.engine.AppPolicy
import dev.doona.android.engine.FailureReason
import dev.doona.android.engine.PerApp
import dev.doona.android.engine.Status
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowVpnService

@RunWith(AndroidJUnit4::class)
@Config(application = TestVpnApplication::class, shadows = [TestVpnPolicy::class, TestVpnBuilder::class, VpnPackageInstallTest.UninstallAwarePackageManager::class])
class VpnPackageInstallTest {
    private val app = ApplicationProvider.getApplicationContext<TestVpnApplication>()
    private val engine get() = app.container.engine as ServiceEngine

    @Before
    fun grantVpnConsent() = ShadowVpnService.setPrepareResult(null)

    @After
    fun stopEngine() = runBlocking { app.scope.coroutineContext.job.cancelAndJoin() }

    @Test
    fun aSystemStartWithNoAppExtrasUsesTheSavedPerAppPolicy() = withService { service ->
        savePolicy(AppPolicy.OnlyListed, setOf(LISTED))
        assertEquals(Service.START_REDELIVER_INTENT, service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1))
        assertEquals(Status.Failed(FailureReason.NoAllowedApps), awaitSession { it.status is Status.Failed }.status)
        assertTrue(app.core.starts.isEmpty())
    }

    @Test
    fun installingAListedPackageHotSwapsAllowListPolicyWithoutRebuildingTun() = assertHotSyncOnInstall(AppPolicy.OnlyListed, ResolvedAppPolicy.MODE_PROXY_ONLY_LISTED, true)

    @Test
    fun installingAListedPackageHotSwapsExcludeListPolicyWithoutRebuildingTun() = assertHotSyncOnInstall(AppPolicy.ExceptListed, ResolvedAppPolicy.MODE_BYPASS_LISTED, false)

    @Test
    fun installingAPreviouslyListedPackageDoesNothingInAllAppsMode() = withService { service ->
        savePolicy(AppPolicy.All, setOf(LISTED))
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
        val running = awaitSession { it.status is Status.Running }
        val policiesBefore = app.core.appPolicies.size
        install(LISTED, 10201)
        packageEvent(Intent.ACTION_PACKAGE_ADDED, LISTED)
        assertEquals(running, engine.controller.session.value)
        assertEquals(1, app.establishCalls)
        assertEquals(policiesBefore, app.core.appPolicies.size)
    }

    @Test
    fun uninstallingLastAllowedPackageFailsClosedWithNoAllowedApps() = withService { service ->
        install(LISTED, 10201)
        savePolicy(AppPolicy.OnlyListed, setOf(LISTED))
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
        awaitSession { it.status is Status.Running }
        shadowOf(app.packageManager).removePackage(LISTED)
        packageEvent(Intent.ACTION_PACKAGE_REMOVED, LISTED)
        assertEquals(Status.Failed(FailureReason.NoAllowedApps), awaitSession { it.status is Status.Failed }.status)
        assertEquals(1, app.establishCalls)
    }

    private fun assertHotSyncOnInstall(policy: AppPolicy, expectedMode: Int, unknownDirect: Boolean) = withService { service ->
        val existing = "com.example.existing"
        val unlisted = "com.example.unlisted"
        install(existing, 10101)
        savePolicy(policy, setOf(existing, LISTED))
        service.onStartCommand(Intent(VpnService.SERVICE_INTERFACE), 0, 1)
        val running = awaitSession { it.status is Status.Running }
        val beforePolicies = app.core.appPolicies.size

        packageEvent(Intent.ACTION_PACKAGE_ADDED, existing, replacing = true)
        install(unlisted, 10102)
        packageEvent(Intent.ACTION_PACKAGE_ADDED, unlisted)
        assertEquals(beforePolicies, app.core.appPolicies.size)

        install(LISTED, 10201)
        packageEvent(Intent.ACTION_PACKAGE_ADDED, LISTED)
        awaitPolicies(beforePolicies + 1)
        assertEquals("no TUN rebuild on package install", 1, app.establishCalls)
        assertEquals(running.generation, engine.controller.session.value.generation)
        assertEquals(FakeCore.AppPolicyCall(expectedMode, listOf(10101, 10201), unknownDirect), app.core.appPolicies.last())

        // Removing one of two listed packages hot-updates UIDs without rebuilding TUN.
        shadowOf(app.packageManager).removePackage(LISTED)
        packageEvent(Intent.ACTION_PACKAGE_REMOVED, LISTED)
        awaitPolicies(beforePolicies + 2)
        assertEquals(1, app.establishCalls)
        assertEquals(FakeCore.AppPolicyCall(expectedMode, listOf(10101), unknownDirect), app.core.appPolicies.last())
    }

    private fun install(name: String, uid: Int) {
        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                packageName = name
                applicationInfo = ApplicationInfo().apply {
                    packageName = name
                    this.uid = uid
                }
            },
        )
    }

    private fun packageEvent(action: String, name: String, replacing: Boolean = false) {
        app.sendBroadcast(Intent(action, Uri.fromParts("package", name, null)).putExtra(Intent.EXTRA_REPLACING, replacing))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun savePolicy(policy: AppPolicy, packages: Set<String>) = runBlocking {
        engine.setPerApp(PerApp(policy, packages)).getOrThrow()
    }

    private fun awaitSession(ready: (Session) -> Boolean): Session = runBlocking {
        withTimeout(5_000) { engine.controller.session.first(ready) }
    }

    private fun awaitPolicies(count: Int) = runBlocking {
        withTimeout(5_000) { while (app.core.appPolicies.size < count) delay(10) }
    }

    private inline fun withService(test: (DoonaVpnService) -> Unit) {
        val lifecycle = Robolectric.buildService(DoonaVpnService::class.java).create()
        try {
            test(lifecycle.get())
        } finally {
            lifecycle.destroy()
        }
    }

    private companion object {
        const val LISTED = "com.example.listed"
    }

    @Implements(className = "android.app.ApplicationPackageManager")
    class UninstallAwarePackageManager : ShadowApplicationPackageManager() {
        @Implementation
        override fun getPackageUid(packageName: String, flags: Int): Int = getApplicationInfo(packageName, flags).uid
    }
}
