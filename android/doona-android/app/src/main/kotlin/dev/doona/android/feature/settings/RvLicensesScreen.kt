package dev.doona.android.feature.settings

import android.content.res.AssetManager
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.doona.android.R
import dev.doona.android.designsystem.rv.LocalFrameInsets
import dev.doona.android.designsystem.rv.Rv
import dev.doona.android.designsystem.rv.RvLargeTitle
import dev.doona.android.designsystem.rv.RvPageEnd
import dev.doona.android.designsystem.rv.RvScrollPage
import dev.doona.android.designsystem.rv.RvSettingsCard
import dev.doona.android.designsystem.rv.RvSettingsColumn
import dev.doona.android.designsystem.rv.RvSettingsNavRow
import dev.doona.android.designsystem.rv.RvSettingsSpace
import dev.doona.android.designsystem.rv.RvSpace
import dev.doona.android.designsystem.rv.RvText
import dev.doona.android.feature.nodes.rememberRowsComposed
import org.json.JSONObject

/** A component or family in the release index, or the localized brand notice. */
@Immutable
internal data class RvLicense(
    val name: String,
    val license: String,
    private val entries: List<JSONObject> = emptyList(),
    private val ranges: JSONObject? = null,
    @StringRes val notice: Int? = null,
) {
    /**
     * Each component once (an entry repeated in the index, or a version written alike, is not said again) with its
     * licence, attribution and notice, then each licence text once under the name of the first file that holds it.
     */
    fun text(assets: AssetManager): String {
        val components = LinkedHashSet<String>()
        val texts = mutableMapOf<String, String>()
        for (entry in entries) {
            val id = entry.getString("name")
            val lines = mutableListOf("$id: ${entry.getString("license")}")
            val attribution = entry.getJSONArray("attribution")
            for (j in 0 until attribution.length()) lines.add(attribution.getString(j))
            entry.getString("notice").takeIf(String::isNotBlank)?.let(lines::add)
            components.add(lines.joinToString("\n\n"))
            val bodies = entry.getJSONArray("bodies")
            for (j in 0 until bodies.length()) texts.getOrPut(bodies.getString(j)) { bodies.getString(j) }
            val extras = entry.getJSONArray("extras")
            for (j in 0 until extras.length()) {
                val extra = extras.getJSONObject(j)
                texts.getOrPut(extra.getString("text")) { "$id: ${extra.getString("file")}" }
            }
        }
        val paragraphs = components.toMutableList()
        val spans = texts.map { (key, label) -> label to checkNotNull(ranges).getJSONArray(key) }.sortedBy { it.second.getInt(0) }
        val bytes = RvLicenses.notices(assets)
        for ((label, span) in spans) {
            val offset = span.getInt(0)
            val length = span.getInt(1)
            require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
            paragraphs.add(label)
            paragraphs.add(String(bytes, offset, length, Charsets.UTF_8))
        }
        return paragraphs.joinToString("\n\n")
    }
}

internal object RvLicenses {
    @Volatile private var noticeBytes: ByteArray? = null

    fun notices(assets: AssetManager): ByteArray = noticeBytes ?: synchronized(this) {
        noticeBytes ?: assets.open("licenses/notices.txt").use { it.readBytes() }.also { noticeBytes = it }
    }

    /** The curated rows, each a component or family: its name on the page, and the index names it covers. */
    private val CURATED = mapOf(
        "AndroidX" to "androidx.*",
        "BoringSSL" to "BoringSSL",
        "Bootstrap Icons" to "Bootstrap Icons brand marks",
        "circle-flags" to "circle-flags",
        "honk" to "honk-*",
        "Inter" to "Inter",
        "Jetpack Compose" to "androidx.compose.*",
        "Kotlin" to "org.jetbrains.kotlin:kotlin-stdlib",
        "kotlinx.coroutines" to "org.jetbrains.kotlinx:kotlinx-coroutines-*",
        "kotlinx.serialization" to "org.jetbrains.kotlinx:kotlinx-serialization-*",
        "Material Symbols" to "Material Symbols Rounded",
        "Noto Sans TC" to "Noto Sans TC",
        "serde" to "serde",
        "tokio" to "tokio",
    )

    fun all(assets: AssetManager): List<RvLicense> = rows(assets).first

    /** 其他元件: every component no curated row covers, by name, its versions in one row (owner, q-licenses-rest 2026-11-29). */
    fun rest(assets: AssetManager): List<RvLicense> = rows(assets).second

    /** The index read once a process: the licences page, 其他元件 and each text ask again for it. */
    @Volatile private var read: Pair<List<RvLicense>, List<RvLicense>>? = null

    /** The curated rows ([all]) and 其他元件's ([rest]) from one read of the index. */
    fun rows(assets: AssetManager): Pair<List<RvLicense>, List<RvLicense>> = read ?: parse(assets).also { read = it }

    private fun parse(assets: AssetManager): Pair<List<RvLicense>, List<RvLicense>> {
        val index = JSONObject(assets.open("licenses/index.json").bufferedReader().use { it.readText() })
        val components = index.getJSONArray("components")
        val entries = List(components.length(), components::getJSONObject)
        val ranges = index.getJSONObject("ranges")
        val curated = CURATED.map { (name, pattern) -> license(name, entries.filter { row(it.getString("name")) == pattern }, ranges) }
        val rest = entries.filter { entry -> row(entry.getString("name")) == null }
            .groupBy { it.getString("name") }
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .map { (name, matches) -> license(name, matches, ranges) }
        return curated to rest
    }

    /** How many curated rows there are: the brand marks' place in [rvLicenseEntries]. */
    val curatedCount: Int get() = CURATED.size

    private fun covers(pattern: String, id: String) = if (pattern.endsWith('*')) id.startsWith(pattern.dropLast(1)) else id == pattern

    /** The one curated row that lists [id]: the narrowest pattern covering it (Compose under Jetpack Compose, not AndroidX). */
    private fun row(id: String) = CURATED.values.filter { covers(it, id) }.maxByOrNull { it.length }

    private fun license(name: String, entries: List<JSONObject>, ranges: JSONObject) =
        RvLicense(name, entries.map { it.getString("license") }.distinct().joinToString(" / "), entries, ranges)
}

/**
 * The last entry: the brand marks of 新增服務規則, which are no component but marks used under their sources' terms
 * (Simple Icons CC0, Wikimedia Commons public domain, Bootstrap Icons MIT), with the trademark notice of
 * `app/src/main/BRAND_ICONS.md`.
 */
@Composable
internal fun rvBrandMarks(): RvLicense = RvLicense(
    stringResource(R.string.rv_license_brand_marks),
    stringResource(R.string.rv_license_brand_marks_licenses),
    notice = R.string.rv_license_brand_marks_text,
)

/**
 * Every entry with a text, in this order: the curated components, the brand marks, then 其他元件's components. Both
 * pages' `onOpen` index it.
 */
@Composable
internal fun rvLicenseEntries(): List<RvLicense> {
    val assets = LocalContext.current.assets
    val (curated, rest) = remember(assets) { RvLicenses.rows(assets) }
    return curated + rvBrandMarks() + rest
}

/**
 * 開放原始碼授權, a page of 設定's 關於, in DNS's language: one card of the curated components, each its name over its
 * licence with no glyph, as DNS's 自訂 row, then 其他元件 with how many it holds ([onOthers]; left out when it holds
 * none), and the brand marks last. A
 * row opens its text ([onOpen], an index of [rvLicenseEntries]). With [others] the page is 其他元件's: its components'
 * rows alone.
 */
@Composable
internal fun RvLicensesScreen(onOpen: (Int) -> Unit, onBack: () -> Unit, onOthers: () -> Unit = {}, others: Boolean = false) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val title = stringResource(if (others) R.string.rv_license_others else R.string.rv_settings_licenses)
    RvScrollPage(title, insets, onBack = onBack, end = RvPageEnd.Inset(RvSettingsSpace.bottom)) { titleBlock ->
        RvLargeTitle(title, titleBlock, insets)
        RvSettingsColumn {
            val entries = rvLicenseEntries()
            val brand = RvLicenses.curatedCount
            val row: @Composable (Int) -> Unit = { i -> RvSettingsNavRow(entries[i].name, null, { onOpen(i) }, entries[i].license, titleKeepWords = false, subtitleKeepWords = false) }
            // 其他元件 holds 188 rows: those that fill the window first, the rest one a frame after.
            val composed = rememberRowsComposed(if (others) entries.size - brand - 1 else 0)
            RvSettingsCard {
                if (others) {
                    for (i in brand + 1 until minOf(entries.size, brand + 1 + composed())) row(i)
                } else {
                    for (i in 0 until brand) row(i)
                    val count = entries.size - brand - 1
                    if (count > 0) RvSettingsNavRow(stringResource(R.string.rv_license_others), null, onOthers, pluralStringResource(R.plurals.rv_license_others_count, count, count))
                    row(brand)
                }
            }
        }
    }
}

/** An entry's text under its name as the large title, a paragraph at a time in the body's 17 sp, in ink. */
@Composable
internal fun RvLicenseText(license: RvLicense, onBack: () -> Unit) {
    val insets = LocalFrameInsets.current ?: WindowInsets.systemBars
    val assets = LocalContext.current.assets
    val notice = license.notice?.let { stringResource(it) }
    val paragraphs = remember(license, notice) { rvParagraphs(notice ?: license.text(assets)) }
    // honk's text is 228 paragraphs: those that fill the window come in the page's first frame, the rest one a frame after.
    val composed = rememberRowsComposed(paragraphs.size)
    RvScrollPage(license.name, insets, onBack = onBack) { titleBlock ->
        RvLargeTitle(license.name, titleBlock, insets)
        Column(Modifier.fillMaxWidth().padding(horizontal = RvSpace.gutter), verticalArrangement = Arrangement.spacedBy(RvSpace.controlStack)) {
            paragraphs.take(composed()).forEach { RvText(it, Rv.type.rowSub, maxLines = Int.MAX_VALUE) }
        }
    }
}

/**
 * A licence file's text as paragraphs for a phone's width: blank lines part paragraphs; inside one, the file's lines
 * wrapped at 80 columns join with a space, but a rule (`-----`), a line after one, and a list item (`*`, `-`, `(a)`,
 * `1.`) keep their own line. Indentation goes; the words stay as the file has them.
 */
internal fun rvParagraphs(text: String): List<String> = text.replace("\r\n", "\n").split(BLANK_LINE).mapNotNull { block ->
    val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) return@mapNotNull null
    buildString {
        lines.forEachIndexed { i, line ->
            if (i > 0) append(if (line.isRule() || lines[i - 1].isRule() || LIST_ITEM.containsMatchIn(line)) "\n" else " ")
            append(line)
        }
    }
}

private fun String.isRule() = all { it == '-' || it == '=' || it == '*' || it == '_' }

private val BLANK_LINE = Regex("\n[ \t]*\n")
private val LIST_ITEM = Regex("""^([*•-] |\([a-z0-9]+\) |[0-9]+\. |[a-z]\) )""")
