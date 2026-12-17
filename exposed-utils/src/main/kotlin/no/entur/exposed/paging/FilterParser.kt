package no.entur.exposed.paging

import com.google.protobuf.Message
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.or

/**
 * A hand-rolled recursive-descent parser for the restricted https://google.aip.dev/160 subset
 * [PagingSupport.parseFilter] supports:
 * ```
 * expression  := term (AND term)*
 * term        := factor (OR factor)*
 * factor      := '(' expression ')' | restriction
 * restriction := fieldPath '=' value
 * fieldPath   := IDENT ('.' IDENT)*
 * value       := IDENT | '-' DIGIT IDENT_CHAR* | '"' (CHAR | '\"' | '\\' | '\*')* '"'
 * ```
 * An unescaped `*` in a quoted value is a wildcard on a property that supports it (see [Filterable.wildcardCondition]),
 * and an ordinary character on any other.
 *
 * `AND`/`OR` are case-sensitive bare words, per spec. Following AIP-160's own precedence, `OR`
 * binds *tighter* than `AND` (the opposite of most languages): `a = X AND b = Y OR b = Z` means
 * `a = X AND (b = Y OR b = Z)`.
 */
internal class FilterParser<T : Message>(
    filter: String,
    private val filterableProperties: FilterableProperties<T>,
) {
    private val length = filter.length
    private val tokens = tokenize(filter)
    private var position = 0

    fun parse(): Op<Boolean> {
        val result = parseExpression()
        require(
            position == tokens.size,
        ) { "Invalid filter: unexpected input after position ${tokens.getOrNull(position)?.start ?: length}" }
        return result
    }

    private fun parseExpression(): Op<Boolean> {
        var result = parseTerm()
        while (peekIsKeyword("AND")) {
            position++
            result = result and parseTerm()
        }
        return result
    }

    private fun parseTerm(): Op<Boolean> {
        var result = parseFactor()
        while (peekIsKeyword("OR")) {
            position++
            result = result or parseFactor()
        }
        return result
    }

    private fun parseFactor(): Op<Boolean> {
        if (peekIs(TokenType.LPAREN)) {
            position++
            val result = parseExpression()
            expect(TokenType.RPAREN)
            return result
        }
        return parseRestriction()
    }

    private fun parseRestriction(): Op<Boolean> {
        val field = expect(TokenType.IDENT)
        expect(TokenType.EQUALS)
        val value = next()
        require(value.type == TokenType.IDENT || value.type == TokenType.STRING) {
            "Invalid filter: expected a value after '${field.text} =' at position ${value.start}"
        }
        return filterableProperties.byName(field.text).wildcardCondition(value.segments)
    }

    private fun peekIs(type: TokenType): Boolean = position < tokens.size && tokens[position].type == type

    private fun peekIsKeyword(keyword: String): Boolean =
        position < tokens.size && tokens[position].type == TokenType.IDENT && tokens[position].text == keyword

    private fun expect(type: TokenType): Token {
        require(peekIs(type)) {
            "Invalid filter: expected '$type' at position ${tokens.getOrNull(position)?.start ?: "end of input"}"
        }
        return tokens[position++]
    }

    private fun next(): Token {
        require(position < tokens.size) { "Invalid filter: unexpected end of input" }
        return tokens[position++]
    }

    private enum class TokenType { LPAREN, RPAREN, EQUALS, IDENT, STRING }

    private data class Token(
        val type: TokenType,
        val text: String,
        val start: Int,
        /** [text] split at each wildcard `*`; just [text] when there is none. */
        val segments: List<String> = listOf(text),
    )

    private companion object {
        fun isIdentChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '.'

        /**
         * Reads the quoted string opening at [start] and returns its unescaped value, split at each unescaped `*`, and the
         * index just past its closing quote. Only `\"`, `\\` and `\*` are valid escapes; any other backslash sequence is
         * rejected.
         */
        fun readQuoted(
            input: String,
            start: Int,
        ): Pair<List<String>, Int> {
            val segments = mutableListOf<String>()
            val segment = StringBuilder()
            var i = start + 1
            while (i < input.length) {
                when (val c = input[i]) {
                    '"' -> {
                        return segments + segment.toString() to i + 1
                    }

                    '*' -> {
                        segments += segment.toString()
                        segment.clear()
                        i++
                    }

                    '\\' -> {
                        require(i + 1 < input.length) {
                            "Invalid filter: unterminated string starting at position $start"
                        }
                        val escaped = input[i + 1]
                        require(escaped == '"' || escaped == '\\' || escaped == '*') {
                            "Invalid filter: unknown escape '\\$escaped' at position $i"
                        }
                        segment.append(escaped)
                        i += 2
                    }

                    else -> {
                        segment.append(c)
                        i++
                    }
                }
            }
            throw IllegalArgumentException("Invalid filter: unterminated string starting at position $start")
        }

        fun tokenize(input: String): List<Token> {
            val tokens = mutableListOf<Token>()
            var i = 0
            while (i < input.length) {
                val c = input[i]
                when {
                    c.isWhitespace() -> {
                        i++
                    }

                    c == '(' -> {
                        tokens += Token(TokenType.LPAREN, "(", i)
                        i++
                    }

                    c == ')' -> {
                        tokens += Token(TokenType.RPAREN, ")", i)
                        i++
                    }

                    c == '=' -> {
                        tokens += Token(TokenType.EQUALS, "=", i)
                        i++
                    }

                    c == '"' -> {
                        val (segments, end) = readQuoted(input, i)
                        tokens += Token(TokenType.STRING, segments.joinToString("*"), i, segments)
                        i = end
                    }

                    // A signed integer literal (e.g. `-1`, `-2147483648`): the sign is only part of a value,
                    // since a field name can't start with `-`, so a `-` followed by a digit starts an IDENT.
                    c == '-' && i + 1 < input.length && input[i + 1].isDigit() -> {
                        val start = i
                        i++
                        while (i < input.length && isIdentChar(input[i])) i++
                        tokens += Token(TokenType.IDENT, input.substring(start, i), start)
                    }

                    isIdentChar(c) -> {
                        val start = i
                        while (i < input.length && isIdentChar(input[i])) i++
                        tokens += Token(TokenType.IDENT, input.substring(start, i), start)
                    }

                    else -> {
                        throw IllegalArgumentException("Invalid filter: unexpected character '$c' at position $i")
                    }
                }
            }
            return tokens
        }
    }
}
