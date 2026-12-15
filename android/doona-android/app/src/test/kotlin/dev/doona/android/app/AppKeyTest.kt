package dev.doona.android.app

import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.serialization.NavKeySerializer
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The back stack keys as process death sees them: Navigation 3 saves each under its class name and finds its
 * serializer by that name (`NavKeySerializer`), which is what `proguard-rules.pro` keeps through R8 for every
 * `@Serializable` class in the app. Every key round-trips, carries only ids (or an opening flag), and the list here is every key there is.
 */
class AppKeyTest {
    private val keys: List<AppKey> = listOf(
        ActivityKey, PoliciesKey, SettingsKey, ConnectionsKey, ConnectionKey("c-1"), TrafficKey(), TrafficKey(upload = true), StatsKey, NodesKey, NodeSearchKey, NodeKey("n-1"), GroupKey("g-Proxy"),
        GroupEditKey("g-Proxy"), GroupNewKey, GroupMembersKey("g-Proxy"), GroupMembersKey(null), GroupOptionKey("g-Proxy", "Default"), GroupOptionKey(null, "Exit"), MainNodeChoiceKey, RulesKey, RuleEditKey("traffic:0"), RuleEditKey(null), TemplateKey, ServiceRulesKey, TemplateImpactKey("t-1", blockAds = true, blockQuic = false), EffectiveConfigKey, RouteTraceKey, SubscriptionsKey, SubAddKey, SubIntervalKey("s1"),
        SubDetailKey("s-1"), PerAppKey, ReportKey, AboutKey, LanguageKey, IntervalKey, LabKey, BackgroundKey, ThemeKey, DnsKey, DnsServersKey, DnsRulesKey, DnsRuleEditKey("request", "dns_request:0"), DnsRuleEditKey("response", null), DiagnosticsKey, DiagPageKey("Flows"), DiagFlowMapKey, DnsRecordKey(3), FlowKey("f-1"), LicensesKey, OtherLicensesKey,
        LicenseTextKey(0), LogLevelKey, GeoIntervalKey, GeoDataKey, ConfigKey, ConfigSkippedKey, ConfigSourceKey("config.dae"), ConfigDiffKey("config.dae", 3),
        ConfigHistoryKey, ConfigRevisionKey(2147483648L),
    )

    @Test
    fun everyKeyIsListedHere() {
        val sealed = AppKey.serializer().descriptor.getElementDescriptor(1).elementDescriptors.map { it.serialName }.toSet()
        assertEquals(sealed, keys.map { it::class.java.name }.toSet())
    }

    @Test
    fun everyKeyRoundTripsUnderItsClassName() {
        val json = Json
        keys.forEach { key ->
            val text = json.encodeToString(NavKeySerializer<NavKey>(), key)
            assertEquals(key, json.decodeFromString(NavKeySerializer<NavKey>(), text))
        }
    }

    @Test
    fun aKeyCarriesOnlyIds() {
        keys.forEach { key ->
            val fields = key::class.java.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            // An id is a string, a line number, or a configuration revision's number (honk's 64-bit `revision`); a flag
            // is the page's opening choice (流量詳情's 上傳), not engine data.
            fields.forEach {
                assertTrue("$key: ${it.name} is ${it.type}", it.type in listOf(String::class.java, Int::class.javaPrimitiveType, Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType))
            }
        }
    }
}
