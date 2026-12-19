package dev.doona.android.honk

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import kotlin.math.ceil

/**
 * The subscription entry honk declares from line [line] (1-based) of its configuration [text], or null when this does not
 * read it, such as a bare URL. A quoted URL can be followed by a block with one option per line.
 */
internal fun daeSubscription(text: String, line: Int): DaeSubscription? {
    val lines = text.split("\n")
    val index = line - 1
    if (index !in lines.indices) return null
    val entry = daeEntry(daeCode(lines[index])) ?: return null
    val close = if (entry.opens) daeClosing(lines, index) ?: return null else null
    return DaeSubscription(lines, index, entry, close)
}

/** One subscription entry on [lines][index], with its block's closing line [close] when it has one. */
internal class DaeSubscription internal constructor(
    private val lines: List<String>,
    private val index: Int,
    private val entry: DaeEntry,
    private val close: Int?,
) {
    private val indent = lines[index].takeWhile { it.isWhitespace() }

    /** The `ua` the entry's block sets; null for honk's default. */
    val userAgent: String? = optionLine("ua")?.let { daeCode(lines[it]).substringAfter(':').trim().unquoted() }

    /** The `route` the entry's block sets for fetching the subscription; null for honk's default. */
    val route: String? = optionLine("route")?.let { daeCode(lines[it]).substringAfter(':').trim().unquoted() }

    /** The whole text with the entry tagged [name]. */
    fun renamed(name: String): String {
        val tag = if (name.matches(BARE_TAG)) name else name.daeQuoted()
        val line = lines[index]
        val renamed = entry.tag?.let { line.replaceRange(indent.length + it.first, indent.length + it.last + 1, tag) }
            ?: line.replaceRange(indent.length, indent.length, "$tag: ")
        return (lines.take(index) + renamed + lines.drop(index + 1)).joinToString("\n")
    }

    /** The whole text with the entry's `ua` set to [userAgent], or taken out when null. */
    fun withUserAgent(userAgent: String?): String = withEntryOption("ua", userAgent?.let { "ua: " + it.daeQuoted() })

    /** The whole text with the entry's `route` set to [route], or taken out when null. */
    fun withRoute(route: String?): String {
        val value = route?.let { "route: " + if (it.matches(BARE_TAG)) it else it.daeQuoted() }
        return withEntryOption("route", value)
    }

    /** The `interval` the entry's block sets, in seconds (0: no periodic refresh); null for honk's default. */
    val updateInterval: Int? = optionLine("interval")?.let { daeDurationSeconds(daeCode(lines[it]).substringAfter(':').trim().unquoted()) }

    /** The whole text with the entry's `interval` set to [seconds], as honk writes it; a one-line entry gains a block. */
    fun withInterval(seconds: Int): String = withEntryOption("interval", "interval: ${seconds}s")

    /**
     * Replace or insert the block's [key] line with [option]. A null [option] removes the line and any block it leaves
     * empty. An entry without a block gains one when an option is set.
     */
    private fun withEntryOption(key: String, option: String?): String {
        val out = lines.toMutableList()
        val head = lines[index]
        if (close != null) {
            val line = optionLine(key)
            when {
                option != null && line != null -> out[line] = out[line].withOption(option)

                option != null -> out.add(index + 1, bodyIndent() + option + eol)

                line != null -> {
                    out.removeAt(line)
                    val closing = close - 1
                    if (daeEntries(out.subList(index + 1, closing)).isEmpty()) {
                        repeat(closing - index) { out.removeAt(index + 1) }
                        val codeEnd = codeEnd(head)
                        out[index] = indent + head.substring(indent.length, codeEnd).removeSuffix("{").trimEnd() + head.substring(codeEnd)
                    }
                }
            }
        } else if (option != null) {
            val codeEnd = codeEnd(head)
            out[index] = head.replaceRange(codeEnd, codeEnd, " {")
            out.addAll(index + 1, listOf(bodyIndent() + option + eol, "$indent}$eol"))
        }
        return out.joinToString("\n")
    }

    /** The block's line setting [key], when the entry has a block that sets one. */
    private fun optionLine(key: String): Int? = close?.let { (index + 1 until it).firstOrNull { line -> isOption(lines[line], key) } }

    private fun isOption(line: String, key: String) = daeCode(line).let { code -> code.startsWith(key) && code.drop(key.length).trimStart().startsWith(":") }

    /** The indent of the block's options: that of its first, or four spaces in from the entry. */
    private fun bodyIndent(): String =
        close?.let { (index + 1 until it).firstOrNull { line -> daeCode(lines[line]).isNotEmpty() } }?.let { lines[it].takeWhile(Char::isWhitespace) } ?: "$indent    "

    /** Where [line]'s code ends, before the space and comment after it. */
    private fun codeEnd(line: String): Int = indent.length + daeCode(line).length

    /** The entry line's ending, a CRLF text's `\r` or none, for the lines added after it. */
    private val eol = if (lines[index].endsWith("\r")) "\r" else ""

    /** This option line set to [option] (`key: value`), its indent and what follows its code (a comment, a `\r`) kept. */
    private fun String.withOption(option: String): String {
        val indent = takeWhile { it.isWhitespace() }
        return indent + option + substring(indent.length + daeCode(this).length)
    }
}

/** The entry line's [tag] range when present, its [url], and whether a block of options [opens] after it. */
internal class DaeEntry(val tag: IntRange?, val url: String, val opens: Boolean)

/** [code] read as a subscription entry; null when it is none this reads. */
internal fun daeEntry(code: String): DaeEntry? {
    var at = 0
    var tag: IntRange? = null
    if (code.firstOrNull() !in QUOTES) {
        val colon = code.indexOf(':').takeIf { it > 0 } ?: return null
        tag = 0 until colon
        at = colon + 1
    } else {
        val end = code.indexOf(code[0], 1).takeIf { it > 0 } ?: return null
        val after = code.substring(end + 1).trimStart()
        if (after.startsWith(":")) {
            tag = 0..end
            at = code.indexOf(':', end) + 1
        }
    }
    while (at < code.length && code[at].isWhitespace()) at++
    val quote = code.getOrNull(at)?.takeIf { it in QUOTES } ?: return null
    val urlEnd = code.indexOf(quote, at + 1).takeIf { it > 0 } ?: return null
    val url = code.substring(at + 1, urlEnd)
    if ("://" !in url) return null
    return when (code.substring(urlEnd + 1).trim()) {
        "" -> DaeEntry(tag, url, opens = false)
        "{" -> DaeEntry(tag, url, opens = true)
        else -> null
    }
}

/**
 * An `interval` value in seconds as honk reads it (`500ms` rounds up, `30s`, `15m`, `6h`, `1d`, compound forms like
 * `1h30m`, or a bare number of seconds); 0, no periodic refresh, for one honk does not read.
 */
internal fun daeDurationSeconds(value: String): Int {
    val text = value.trim()
    if (text.isEmpty()) return 0
    text.toLongOrNull()?.let { count -> return if (count < 0L) 0 else count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
    var pos = 0
    var totalSeconds = 0.0
    for (match in DURATION_PART.findAll(text)) {
        if (match.range.first != pos) return 0
        pos = match.range.last + 1
        val amount = match.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return 0
        totalSeconds += durationUnitSeconds(amount, match.groupValues[2]) ?: return 0
        if (!totalSeconds.isFinite()) return Int.MAX_VALUE
    }
    if (pos != text.length) return 0
    val rounded = ceil(totalSeconds)
    return if (rounded >= Int.MAX_VALUE.toDouble()) Int.MAX_VALUE else rounded.toInt()
}

private fun durationUnitSeconds(amount: Double, unit: String): Double? = when (unit) {
    "ms" -> amount / MS_PER_SECOND
    "s" -> amount
    "m" -> amount * 60.0
    "h" -> amount * 3_600.0
    "d" -> amount * 86_400.0
    else -> null
}

private const val MS_PER_SECOND = 1000.0

private val DURATION_PART = Regex("""(\d+(?:\.\d+)?)(ms|s|m|h|d)""")

/** honk's refresh interval for a subscription whose entry sets none, in seconds. */
internal const val DAE_DEFAULT_INTERVAL = 86_400

/** The line closing the block [lines][open] opens, or null when the block is unclosed. */
private fun daeClosing(lines: List<String>, open: Int): Int? {
    var depth = 0
    for (i in open + 1 until lines.size) {
        val code = daeCode(lines[i])
        if (code == "}") {
            if (depth == 0) return i
            depth--
        } else if (daeOpens(code)) {
            depth++
        }
    }
    return null
}

/** [this] in single quotes, or double when it holds one; honk's dae has no escape, so one holding both is refused. */
internal fun String.daeQuoted(): String = when {
    '\n' in this || ('\'' in this && '"' in this) -> throw EngineException(ErrorCode.InvalidArgument)
    '\'' in this -> "\"$this\""
    else -> "'$this'"
}

private fun String.unquoted(): String = if (length >= 2 && first() in QUOTES && last() == first()) substring(1, length - 1) else this

private val QUOTES = setOf('\'', '"')

/** A tag honk reads without quotes. */
private val BARE_TAG = Regex("[A-Za-z0-9_-]+")
