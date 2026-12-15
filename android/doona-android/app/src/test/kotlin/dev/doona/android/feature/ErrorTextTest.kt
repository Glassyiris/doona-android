package dev.doona.android.feature

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.doona.android.R
import dev.doona.android.engine.ErrorCode
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class ErrorTextTest {
    /** A failure banner says why with [reasonRes]: no two codes share a line, so no reason hides another. */
    @Test
    fun `every error code has its own reason line`() {
        val reasons = ErrorCode.entries.map { it.reasonRes() }
        assertEquals(ErrorCode.entries.size, reasons.toSet().size)
    }

    /** Each code reads its own sentence in every locale, so swapping two resources or two sentences fails here. */
    @Test
    fun `each error code says its own sentence in every locale`() {
        val expected = mapOf(
            ErrorCode.InvalidArgument to Triple(R.string.rv_reason_invalid_argument, "這個值無效。", "这个值无效。"),
            ErrorCode.NotFound to Triple(R.string.rv_reason_not_found, "這個項目已不存在。", "这个项目已不存在。"),
            ErrorCode.Unsupported to Triple(R.string.rv_reason_unsupported, "honk 不支援這項操作。", "honk 不支持此操作。"),
            ErrorCode.DuplicateProviderName to Triple(R.string.rv_reason_duplicate_provider_name, "已有同名訂閱，請使用其他名稱。", "已有同名订阅，请使用其他名称。"),
            ErrorCode.DuplicateProviderUrl to Triple(R.string.rv_reason_duplicate_provider_url, "這個連結已經加過。", "此链接已添加。"),
            ErrorCode.FileExists to Triple(R.string.rv_reason_file_exists, "已有同名的檔案。", "已有同名文件。"),
            ErrorCode.FetchFailed to Triple(R.string.rv_reason_fetch_failed, "無法下載訂閱。", "无法下载订阅。"),
            ErrorCode.TooLarge to Triple(R.string.rv_reason_too_large, "訂閱內容太大。", "订阅内容太大。"),
            ErrorCode.RequestTooLarge to Triple(R.string.rv_reason_request_too_large, "請求內容太大。", "请求内容太大。"),
            ErrorCode.ParseFailed to Triple(R.string.rv_reason_parse_failed, "無法解析訂閱內容。", "无法解析订阅内容。"),
            ErrorCode.NoNodes to Triple(R.string.rv_reason_no_nodes, "訂閱未包含節點。", "订阅未包含节点。"),
            ErrorCode.Busy to Triple(R.string.rv_reason_busy, "另一項變更正在進行。", "另一项更改正在进行。"),
            ErrorCode.Internal to Triple(R.string.rv_reason_internal, "doona 發生內部錯誤。", "doona 发生内部错误。"),
            ErrorCode.ProbeIncomplete to Triple(R.string.rv_reason_probe_incomplete, "honk 未能完成這次延遲測試。", "honk 未能完成这次延迟测试。"),
            ErrorCode.LocalNetwork to Triple(R.string.rv_reason_local_network, "無法連線至區域網路上的位址。", "无法连接局域网中的地址。"),
            ErrorCode.DnsFailed to Triple(R.string.rv_reason_dns_failed, "DNS 查詢失敗。", "DNS 查询失败。"),
            ErrorCode.StorageFull to Triple(R.string.rv_reason_storage_full, "裝置儲存空間不足。", "设备存储空间不足。"),
            ErrorCode.WriteFailed to Triple(R.string.rv_reason_write_failed, "無法寫入 doona 的資料檔。", "无法写入 doona 的数据文件。"),
            ErrorCode.Conflict to Triple(R.string.rv_reason_conflict, "讀取後設定檔已變更。", "读取后配置文件已更改。"),
            ErrorCode.SourceLimit to Triple(R.string.rv_reason_source_limit, "檔案過多或過大。", "文件过多或过大。"),
            ErrorCode.NonNativeSource to Triple(R.string.rv_reason_non_native_source, "這不是 honk 設定檔。", "这不是 honk 配置文件。"),
            ErrorCode.ActivationFailed to Triple(R.string.rv_reason_activation_failed, "設定檔無法啟用。", "配置文件无法启用。"),
            ErrorCode.Unconfirmed to Triple(R.string.rv_reason_unconfirmed, "honk 未確認這項變更，可能已經生效。", "honk 未确认这项更改，可能已经生效。"),
            ErrorCode.PublicationDegraded to Triple(R.string.rv_reason_publication_degraded, "新節點已套用，但 honk 處於降級狀態。", "新节点已应用，但 honk 处于降级状态。"),
            ErrorCode.PublicationRejected to Triple(R.string.rv_reason_publication_rejected, "honk 拒絕套用新節點。", "honk 拒绝应用新节点。"),
            ErrorCode.InUse to Triple(R.string.rv_reason_in_use, "仍有群組或代理鏈使用這個節點，請先從中移除。", "仍有策略组或代理链使用这个节点，请先从中移除。"),
            ErrorCode.Refused to Triple(R.string.rv_reason_refused, "honk 拒絕這項變更。", "honk 拒绝这项更改。"),
            ErrorCode.RateLimited to Triple(R.string.rv_reason_rate_limited, "請求過多，請稍後再試。", "请求过多，请稍后再试。"),
            ErrorCode.SecretInContent to Triple(R.string.rv_reason_secret_in_content, "內容含有 honk 的 API 金鑰，honk 不會儲存。", "内容含有 honk 的 API 密钥，honk 不会保存。"),
            ErrorCode.ListTooLarge to Triple(R.string.rv_reason_list_too_large, "清單太大，honk 無法傳送。", "列表太大，honk 无法发送。"),
            ErrorCode.ReadFailed to Triple(R.string.rv_reason_read_failed, "honk 暫時無法讀取。", "honk 暂时无法读取。"),
            ErrorCode.Offline to Triple(R.string.rv_reason_offline, "裝置無網路連線。", "设备无网络连接。"),
            ErrorCode.TunSetting to Triple(R.string.rv_reason_tun_setting, "設定檔含有手機版不支援的 TUN 選項。", "配置文件含有手机版不支持的 TUN 选项。"),
        )
        val english = mapOf(
            ErrorCode.InvalidArgument to "The value is not valid.",
            ErrorCode.NotFound to "It no longer exists.",
            ErrorCode.Unsupported to "honk does not support this action.",
            ErrorCode.DuplicateProviderName to "A subscription already uses this name. Choose another name.",
            ErrorCode.DuplicateProviderUrl to "This link is already added.",
            ErrorCode.FileExists to "A file with this name already exists.",
            ErrorCode.FetchFailed to "The subscription could not be downloaded.",
            ErrorCode.TooLarge to "Its content is too large.",
            ErrorCode.RequestTooLarge to "The request is too large.",
            ErrorCode.ParseFailed to "Its content could not be parsed.",
            ErrorCode.NoNodes to "It has no nodes.",
            ErrorCode.Busy to "Another change is in progress.",
            ErrorCode.Internal to "doona had an internal error.",
            ErrorCode.ProbeIncomplete to "honk could not finish this latency test.",
            ErrorCode.LocalNetwork to "An address on the local network could not be reached.",
            ErrorCode.DnsFailed to "The DNS lookup failed.",
            ErrorCode.StorageFull to "The device's storage is full.",
            ErrorCode.WriteFailed to "doona could not write its data file.",
            ErrorCode.Conflict to "The configuration changed after it was read.",
            ErrorCode.SourceLimit to "There are too many files, or they are too large.",
            ErrorCode.NonNativeSource to "It is not a honk configuration.",
            ErrorCode.ActivationFailed to "The configuration could not be activated.",
            ErrorCode.Unconfirmed to "honk did not confirm the change; it may already be in effect.",
            ErrorCode.PublicationDegraded to "The new nodes are applied, but honk is running degraded.",
            ErrorCode.PublicationRejected to "honk refused to apply the new nodes.",
            ErrorCode.InUse to "A group or proxy chain still uses it. Remove it there first.",
            ErrorCode.Refused to "honk refused the change.",
            ErrorCode.RateLimited to "Too many requests. Try again shortly.",
            ErrorCode.SecretInContent to "It contains honk's API secret, which honk will not save.",
            ErrorCode.ListTooLarge to "The list is too large for honk to send.",
            ErrorCode.ReadFailed to "honk could not read it right now.",
            ErrorCode.Offline to "The device has no network.",
            ErrorCode.TunSetting to "The configuration has TUN options the phone app does not support.",
        )
        assertEquals(ErrorCode.entries.toSet(), expected.keys)
        val (tw, cn, en) = listOf(Locale.TRADITIONAL_CHINESE, Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH).map(::localized)
        for ((code, line) in expected) {
            val (res, zhTw, zhCn) = line
            assertEquals(code.name, res, code.reasonRes())
            assertEquals(code.name, zhTw, tw.getString(code.reasonRes()))
            assertEquals(code.name, zhCn, cn.getString(code.reasonRes()))
            assertEquals(code.name, english.getValue(code), en.getString(code.reasonRes()))
        }
    }

    /** A read that failed with Busy says honk is not answering, in every locale; a write keeps 「另一項變更正在套用。」, and other codes read alike. */
    @Test
    fun `a busy read says honk is not answering and a busy write another change`() {
        val (tw, cn, en) = listOf(Locale.TRADITIONAL_CHINESE, Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH).map(::localized)
        val read = ErrorCode.Busy.readMessageRes()
        assertEquals(listOf("honk 暫時無法回應。", "honk 暂时无法响应。", "honk cannot answer right now."), listOf(tw, cn, en).map { it.getString(read) })
        assertEquals("另一項變更正在套用。", tw.getString(ErrorCode.Busy.messageRes()))
        assertEquals(ErrorCode.entries - ErrorCode.Busy, ErrorCode.entries.filter { it.readMessageRes() == it.messageRes() })
    }

    private fun localized(locale: Locale): Context {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(app.resources.configuration).apply { setLocale(locale) }
        return app.createConfigurationContext(config)
    }
}
