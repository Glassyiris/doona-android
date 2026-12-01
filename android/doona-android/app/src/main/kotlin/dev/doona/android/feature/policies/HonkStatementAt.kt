package dev.doona.android.feature.policies

import dev.doona.android.engine.EngineException
import dev.doona.android.engine.ErrorCode
import dev.doona.android.honk.HonkConfig
import dev.doona.android.honk.HonkSource
import dev.doona.android.honk.HonkSourceAt
import dev.doona.android.honk.daeBlock
import dev.doona.android.honk.daeCode

/**
 * A statement honk reports (a routing or DNS rule) on its line of its file: the edits the rule pages write, each the
 * file and its new text, which honk checks before it takes it. Each keeps the line's indent.
 */
internal class HonkStatementAt(val source: HonkSource, val line: Int) {
    private val lines = source.content.split('\n')
    private val ending = if (lines[line - 1].endsWith('\r')) "\r" else ""
    private val indent = lines[line - 1].takeWhile(Char::isWhitespace)

    /** The line as written. */
    val text: String get() = lines[line - 1]

    /** The statement as written, its comment dropped. */
    val code: String get() = daeCode(lines[line - 1])

    /** The line after its indent, its comment included. */
    private val body: String get() = text.removeSuffix("\r").drop(indent.length)

    /** The file with [text] in place of the statement, the line's comment kept after it. */
    fun replaced(text: String): Pair<HonkSource, String> {
        val comment = if (code.isEmpty()) "" else body.drop(code.length)
        return source to lines.mapIndexed { i, it -> if (i == line - 1) indent + text + comment + ending else it }.joinToString("\n")
    }

    /** The file without the statement's line. */
    fun removed(): Pair<HonkSource, String> = source to lines.filterIndexed { i, _ -> i != line - 1 }.joinToString("\n")

    /** The file with each of [texts] on a line of its own before the statement, in order. */
    fun before(texts: List<String>): Pair<HonkSource, String> = source to (lines.take(line - 1) + texts.map { indent + it + ending } + lines.drop(line - 1)).joinToString("\n")

    /**
     * The file with this statement and [other] (on another line of the same file) in each other's place, each with its
     * comment: a comment describes its statement.
     */
    fun swapped(other: HonkStatementAt): Pair<HonkSource, String> {
        if (other.source.id != source.id) throw EngineException(ErrorCode.InvalidArgument)
        return source to lines.mapIndexed { i, it ->
            when (i) {
                line - 1 -> indent + other.body + ending
                other.line - 1 -> other.indent + body + other.ending
                else -> it
            }
        }.joinToString("\n")
    }

    /**
     * The file with this statement moved past [other] (on another line of the same file): to just after it when it is
     * below, or just before it when above. Each goes with the comment lines directly above it, up to a blank line or a
     * line of [rules] (the 1-based lines of the file's rules, a paused rule's comment among them), as 策略's groups move.
     */
    fun movedPast(other: HonkStatementAt, rules: Set<Int>): Pair<HonkSource, String> {
        if (other.source.id != source.id) throw EngineException(ErrorCode.InvalidArgument)
        val block = withComments(rules)
        val anchor = other.withComments(rules)
        val rest = lines.filterIndexed { i, _ -> i !in block }
        val insert = if (anchor.first > block.last) anchor.last + 1 - block.count() else anchor.first
        return source to (rest.take(insert) + lines.slice(block) + rest.drop(insert)).joinToString("\n")
    }

    /** The statement's 0-based line with the comment lines directly above it, up to a blank line or a line of [rules]. */
    private fun withComments(rules: Set<Int>): IntRange {
        var first = line - 1
        while (first > 0 && lines[first - 1].isNotBlank() && daeCode(lines[first - 1]).isEmpty() && first !in rules) first--
        return first..line - 1
    }
}

/**
 * Where [at] says honk read [expression] in [config]. The line must still hold it (spaces aside), else the file changed
 * since honk loaded it: [ErrorCode.Busy]. A null [expression] takes the line as it is.
 */
internal fun statementAt(config: HonkConfig, at: HonkSourceAt?, expression: String?): HonkStatementAt {
    at ?: throw EngineException(ErrorCode.InvalidArgument)
    val source = config.sources.firstOrNull { it.id == at.sourceId } ?: throw EngineException(ErrorCode.Busy)
    if (at.line !in 1..source.content.lines().size) throw EngineException(ErrorCode.Busy)
    val statement = HonkStatementAt(source, at.line)
    if (expression != null && unspaced(statement.code) != unspaced(expression)) throw EngineException(ErrorCode.Busy)
    return statement
}

/** [text] without the whitespace outside quotes: honk's display text may space a statement unlike its source. */
private fun unspaced(text: String): String {
    var quote: Char? = null
    return text.filter { char ->
        when {
            quote != null -> true.also { if (char == quote) quote = null }
            char == '\'' || char == '"' -> true.also { quote = char }
            else -> !char.isWhitespace()
        }
    }
}

/**
 * The lines a rule written over several lines spans, from [at] on: (line number, text) while the code of those lines,
 * spaces aside, makes up [expression]. Null for a rule on one line, or when the lines no longer hold it.
 */
internal fun statementLines(config: HonkConfig, at: HonkSourceAt?, expression: String): List<Pair<Int, String>>? {
    at ?: return null
    val lines = config.sources.firstOrNull { it.id == at.sourceId }?.content?.lines() ?: return null
    val want = expression.filterNot(Char::isWhitespace)
    var got = ""
    for (i in at.line - 1 until lines.size) {
        got += daeCode(lines[i]).filterNot(Char::isWhitespace)
        if (!want.startsWith(got)) return null
        if (got == want) return if (i == at.line - 1) null else (at.line - 1..i).map { it + 1 to lines[it].trimEnd() }
    }
    return null
}

/**
 * The file with [texts] as new statements of the block at [path]: before the explicit [fallback], else last in the last
 * file's block, made with whatever levels are missing at the end of the entry file when no file has one.
 */
internal fun insertStatements(config: HonkConfig, fallback: HonkSourceAt?, texts: List<String>, vararg path: String): Pair<HonkSource, String> {
    val (source, text) = if (fallback != null) statementAt(config, fallback, null).before(texts) else appended(config, texts, path)
    if (!source.writable) throw EngineException(ErrorCode.NonNativeSource)
    return source to text
}

private fun appended(config: HonkConfig, texts: List<String>, path: Array<out String>): Pair<HonkSource, String> {
    var lines = texts
    for (depth in path.size downTo 1) {
        val level = path.copyOfRange(0, depth)
        val file = config.files.lastOrNull { daeBlock(it.content, *level) != null }
        if (file == null) {
            lines = listOf("${path[depth - 1]} {") + lines.map { "    $it" } + "}"
            continue
        }
        val all = file.content.split('\n')
        val close = daeBlock(file.content, *level)!!.last + 1
        val ending = if (all[close].endsWith('\r')) "\r" else ""
        val indent = all[close].takeWhile(Char::isWhitespace) + "    "
        return file to (all.take(close) + lines.map { indent + it + ending } + all.drop(close)).joinToString("\n")
    }
    val main = config.main
    return main to main.content + (if (main.content.isEmpty() || main.content.endsWith('\n')) "" else "\n") + lines.joinToString("\n", postfix = "\n")
}
