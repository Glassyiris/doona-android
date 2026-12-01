package dev.doona.android.prototype.rv.connections

import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import dev.doona.android.R
import dev.doona.android.designsystem.rv.RvTheme
import dev.doona.android.designsystem.rv.rvSystemScheme
import dev.doona.android.feature.connections.RvConnectionGroup
import dev.doona.android.feature.connections.RvConnectionNode
import dev.doona.android.feature.model.text
import dev.doona.android.prototype.rv.RV_TEST_MS
import dev.doona.android.prototype.rv.data.RV_NOW
import dev.doona.android.prototype.rv.policy.RvConnection
import dev.doona.android.prototype.rv.policy.RvPolicyData
import kotlinx.coroutines.delay

/**
 * A connection's page on the sample. 關閉連線 closes it as the app's does on honk, at the sample's pace: for [RV_TEST_MS]
 * the row says it is busy and takes no tap, then the connection is closed and the page goes ([onClose]). The page is read
 * at [nowEpochMs]: the connection keeps its age at [RV_NOW], so on the phone it started that long before the phone's clock.
 */
@Composable
internal fun RvConnectionDetail(
    connection: RvConnection,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onNewRule: () -> Unit,
    nowEpochMs: Long = RV_NOW,
) {
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(closing) {
        if (!closing) return@LaunchedEffect
        delay(RV_TEST_MS)
        onClose()
    }
    val detail = with(connection) {
        dev.doona.android.feature.connections.RvConnection(
            host, host, port, hasDomain, app, packageName, udp, downBytes.toULong(), upBytes.toULong(), startedAtEpochMs + nowEpochMs - RV_NOW,
            rule.match, RvPolicyData.allRules.indexOf(rule) + 1,
            group?.let { RvConnectionGroup(it.name.text(), it.kind) },
            node?.let { RvConnectionNode(it.name, it.protocol, it.place) }, rule.end.takeIf { group == null },
        )
    }
    val close = if (closing) null else ({ closing = true })
    dev.doona.android.feature.connections.RvConnectionDetail(detail, onBack, close, onNewRule, nowEpochMs, closeNotice = if (closing) stringResource(R.string.rv_a11y_busy) else null)
}

@Preview(name = "Light", locale = "zh-rTW", widthDp = 412, heightDp = 915)
@Preview(name = "Dark", locale = "zh-rTW", widthDp = 412, heightDp = 915, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun RvConnectionDetailPreview() {
    val dark = isSystemInDarkTheme()
    RvTheme(rvSystemScheme(dark), dark) { RvConnectionDetail(RvPolicyData.connections[3], onBack = {}, onClose = {}, onNewRule = {}) }
}
