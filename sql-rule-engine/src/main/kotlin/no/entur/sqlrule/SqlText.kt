package no.entur.sqlrule

/** [sql] split up the way DuckDB's lexer does, so a `;` or a name in a string or a comment isn't taken for code. */
internal class SqlText(
    private val sql: String,
) {
    /** [sql] without the `;` that ends it and whatever follows, when that is only comments and more `;`; else all of it. */
    val statement: String

    /** [sql] with each comment replaced by a space. */
    val withoutComments: String

    init {
        val code = StringBuilder()
        var terminator: Int? = null
        var position = 0
        while (position < sql.length) {
            val commentEnd = commentEnd(position)
            val end = commentEnd ?: tokenEnd(position)
            if (commentEnd != null) {
                code.append(' ')
            } else {
                code.append(sql, position, end)
                if (sql[position] == ';') {
                    terminator = terminator ?: position
                } else if (!sql[position].isWhitespace()) {
                    terminator = null
                }
            }
            position = end
        }
        statement = terminator?.let { sql.substring(0, it) } ?: sql
        withoutComments = code.toString()
    }

    private fun commentEnd(start: Int): Int? =
        when {
            sql.startsWith("--", start) -> sql.indexOfAny(charArrayOf('\n', '\r'), start).orEnd()
            sql.startsWith("/*", start) -> blockCommentEnd(start)
            else -> null
        }

    /** Block comments nest. */
    private fun blockCommentEnd(start: Int): Int {
        var depth = 0
        var position = start
        while (position < sql.length) {
            when {
                sql.startsWith("/*", position) -> {
                    depth++
                }

                sql.startsWith("*/", position) -> {
                    depth--
                }

                else -> {
                    position++
                    continue
                }
            }
            position += 2
            if (depth == 0) return position
        }
        return sql.length
    }

    /** The end of the string, quoted name or word at [start], or of its one character. A doubled quote reads as two strings, which end the same. */
    private fun tokenEnd(start: Int): Int {
        val first = sql[start]
        if (first == '\'' || first == '"') return after(first.toString(), start + 1)
        if (first == '$') {
            val tag = DOLLAR_TAG.matchAt(sql, start)?.value ?: return start + 1
            return after(tag, start + tag.length)
        }
        if (!first.isWordPart()) return start + 1
        var end = start
        while (end < sql.length && (sql[end].isWordPart() || sql[end] == '$')) end++
        val isEscapeString = end - start == 1 && first in "eE" && sql.getOrNull(end) == '\''
        return if (isEscapeString) escapeStringEnd(end + 1) else end
    }

    /** `E'...'`, where a backslash escapes a quote. */
    private fun escapeStringEnd(start: Int): Int {
        var position = start
        while (position < sql.length) {
            when (sql[position]) {
                '\\' -> position += 2
                '\'' -> return position + 1
                else -> position++
            }
        }
        return sql.length
    }

    private fun after(
        closing: String,
        from: Int,
    ): Int = sql.indexOf(closing, from).let { if (it < 0) sql.length else it + closing.length }

    private fun Int.orEnd(): Int = if (this < 0) sql.length else this

    private fun Char.isWordPart(): Boolean = isLetterOrDigit() || this == '_'

    private companion object {
        val DOLLAR_TAG = Regex("""\$(?:[\p{L}_][\p{L}\p{N}_]*)?\$""")
    }
}
