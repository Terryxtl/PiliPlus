package com.example.piliplus.nativeapp

import androidx.compose.runtime.saveable.listSaver

internal data class FormulaSpan(val start: Int, val rendered: String, val raw: String)
internal val FormulaSaver = listSaver<List<FormulaSpan>, Any>(
    save = { spans -> spans.flatMap { listOf(it.start, it.rendered, it.raw) } },
    restore = { values -> values.chunked(3).map { FormulaSpan(it[0] as Int, it[1] as String, it[2] as String) } }
)

// Shift untouched spans with the edit. Never restore over text the user changed.
internal fun List<FormulaSpan>.afterEdit(before: String, after: String): List<FormulaSpan> {
    if (before == after || isEmpty()) return this
    val prefix = before.commonPrefixWith(after).length
    val suffix = before.drop(prefix).commonSuffixWith(after.drop(prefix)).length
    return mapNotNull {
        when {
            it.start + it.rendered.length <= prefix -> it
            it.start >= before.length - suffix -> it.copy(start = it.start + after.length - before.length)
            else -> null
        }
    }
}

internal fun List<FormulaSpan>.restoreFormulas(text: String) = asReversed().fold(text) { result, item ->
    if (result.startsWith(item.rendered, item.start))
        result.replaceRange(item.start, item.start + item.rendered.length, item.raw) else result
}

internal data class ReplyFormula(val text: String, val spans: List<FormulaSpan>, val warnings: List<String>)

// Scan inline and display math, leaving escaped dollars and invalid spans in place.
internal fun replyFormula(input: String): ReplyFormula {
    val spans = mutableListOf<FormulaSpan>()
    val warnings = mutableListOf<String>()
    val out = StringBuilder()
    var i = 0
    while (i < input.length) {
        if (input.startsWith("\\$", i)) {
            out.append(input, i, i + 2)
            i += 2
            continue
        }
        if (input[i] != '$') {
            out.append(input[i++])
            continue
        }
        val mark = if (input.startsWith("$$", i)) "$$" else "$"
        val start = i + mark.length
        var end = start
        while (end < input.length && !input.startsWith(mark, end)) {
            end += if (input.startsWith("\\$", end)) 2 else 1
        }
        if (end >= input.length) {
            out.append(input.substring(i))
            break
        }
        val raw = input.substring(i, end + mark.length)
        val converted = try {
            MathReader(input.substring(start, end)).read().replace(Regex(" +"), " ").also {
                require(it.isNotBlank()) { "空公式" }
            }
        } catch (e: IllegalArgumentException) {
            warnings += e.message ?: "格式错误"
            null
        }
        if (converted != null) spans += FormulaSpan(out.length, converted, raw)
        out.append(converted ?: raw)
        i = end + mark.length
    }
    return ReplyFormula(out.toString(), spans, warnings.distinct())
}

private class MathReader(private val source: String) {
    private var pos = 0
    private var depth = 0
    private val symbols = ReplyMathSymbols

    fun read(stop: String? = null): String = buildString {
        require(++depth <= 32) { "嵌套过深" }
        while (pos < source.length && (stop == null || !source.startsWith(stop, pos))) {
            val c = source[pos]
            if (c == '^' || c == '_') {
                pos++
                append(script(c, atom()))
            } else append(atom())
            require(length <= REPLY_LIMIT) { "公式过长" }
        }
        if (stop != null) {
            require(pos < source.length) { "缺少 $stop" }
            pos += stop.length
        }
        depth--
    }

    private fun atom(): String {
        require(pos < source.length) { "缺少参数" }
        return when (val c = source[pos++]) {
            '{' -> read("}")
            '}' -> throw IllegalArgumentException("多余的 }")
            '\\' -> command()
            else -> if (c.isHighSurrogate() && source.getOrNull(pos)?.isLowSurrogate() == true)
                "$c" + source[pos++] else c.toString()
        }
    }

    private fun group(): String {
        while (source.getOrNull(pos) == ' ') pos++
        require(source.getOrNull(pos) == '{') { "缺少 {" }
        return atom()
    }

    private fun command(): String {
        val start = pos
        require(pos < source.length) { "命令不完整" }
        while (pos < source.length && (source[pos] in 'a'..'z' || source[pos] in 'A'..'Z')) pos++
        if (start == pos) {
            val c = source[pos++]
            if (c in "{}&%#_$[]~ ") return c.toString()
            if (c == '\\') return "\n"
        }
        val name = source.substring(start, pos)
        symbols.sym[name]?.let { return it }
        symbols.voidCmds[name]?.let { return it }
        symbols.accents[name]?.let { return group() + it }
        symbols.styleCmds[name]?.let { return styled(group(), it) }
        return when (name) {
            "text", "mathrm", "rm", "operatorname", "emph", "mathnormal" -> group()
            "frac", "dfrac", "tfrac" -> wrap(group()) + "/" + wrap(group())
            "sqrt" -> {
                val degree = if (source.getOrNull(pos) == '[') {
                    pos++
                    script('^', read("]"))
                } else ""
                val body = group()
                degree + "√" + if (body.codePointCount(0, body.length) == 1 || body.all(Char::isDigit)) body else "($body)"
            }
            "binom", "dbinom", "tbinom" -> "C(" + group() + ", " + group() + ")"
            "pmod" -> "(mod " + group() + ")"
            "bmod" -> "mod "
            "det" -> if (source.getOrNull(pos) == '{') "det(" + group() + ")" else "det"
            "overset", "underset", "stackrel" -> {
                val label = group()
                group() + "($label)"
            }
            "color" -> { group(); group() }
            "begin" -> {
                val env = group()
                val body = read("\\end{$env}")
                if (env in setOf("matrix", "pmatrix", "bmatrix", "vmatrix", "Vmatrix", "smallmatrix"))
                    matrix(body) else body
            }
            else -> throw IllegalArgumentException("\\$name")
        }
    }

    private fun wrap(value: String): String {
        var level = 0
        for (c in value) {
            if (c == '(') level++ else if (c == ')') level--
            else if (level == 0 && c in "+-= /" && value.length > 1) return "($value)"
        }
        return value
    }

    private fun script(mark: Char, value: String): String {
        val glyphs = if (mark == '^') symbols.supMap else symbols.subMap
        return buildString {
            for (c in value) append(glyphs[c.toString()] ?: return if (value.length == 1 && !c.isLetterOrDigit())
                value else "$mark($value)")
        }
    }

    private fun styled(value: String, style: String): String = buildString {
        val offsets = symbols.styles.getValue(style)
        for (c in value) appendCodePoint(symbols.holes[style + c] ?: when (c) {
            in 'A'..'Z' -> offsets[0] + (c - 'A')
            in 'a'..'z' -> offsets[1] + (c - 'a')
            in '0'..'9' -> if (offsets[2] == 0) c.code else offsets[2] + (c - '0')
            else -> c.code
        })
    }

    private fun matrix(body: String): String {
        val rows = body.lines().filter { it.isNotBlank() }.map { it.split('&').map(String::trim) }
        require(rows.isNotEmpty()) { "空矩阵" }
        if (rows.size == 1) return "[ " + rows.first().joinToString(" ") + " ]"
        val widths = (0 until rows.maxOf { it.size }).map { i -> 4 + rows.maxOf { it.getOrNull(i).orEmpty().length } }
        val width = widths.sum() + widths.size - 1
        require((width + 3) * (rows.size + 2) <= REPLY_LIMIT + 1) { "矩阵过大" }
        val pad = "\u2007"
        return buildString {
            append("┌" + pad.repeat(width) + "┐")
            for (row in rows) append(widths.indices.joinToString(pad, "\n│", "│") { i ->
                val cell = row.getOrNull(i).orEmpty()
                val n = widths[i] - cell.length
                pad.repeat(n / 2) + cell + pad.repeat(n - n / 2)
            })
            append("\n└" + pad.repeat(width) + "┘")
        }
    }
}
