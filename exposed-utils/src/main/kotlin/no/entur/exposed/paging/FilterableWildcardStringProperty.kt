package no.entur.exposed.paging

import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Message
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ComparisonOp
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.stringParam

/**
 * [FilterableProperty] for a singular string column whose `=` is always an `ILIKE`, with or without a wildcard, so it
 * always ignores case. Each `*` becomes a `%`, matching any text, none included: `"*journey*"` is
 * `ILIKE '%journey%'`, `"journey*"` is `ILIKE 'journey%'` and `"journey"` is `ILIKE 'journey'`.
 */
class FilterableWildcardStringProperty<T : Message> internal constructor(
    path: List<FieldDescriptor>,
    /** The column to filter on. */
    private val column: Column<String>,
) : FilterableProperty<T>(path) {
    init {
        require(descriptor.javaType == FieldDescriptor.JavaType.STRING) {
            "'$name' is not a string field, so it can't be filtered on as one"
        }
    }

    /** [column] is [value], ignoring case. A `*` in [value] is an ordinary character here. */
    override fun equalCondition(value: String): Op<Boolean> = wildcardCondition(listOf(value))

    /** [column] is [segments] in order with any text between them, ignoring case. `_` and `%` are not wildcards. */
    override fun wildcardCondition(segments: List<String>): Op<Boolean> {
        val pattern =
            segments.joinToString("%") { segment ->
                segment.replace(LIKE_SPECIAL_CHARACTER) { "\\${it.value}" }
            }
        return ILikeOp(column, stringParam(pattern))
    }

    /**
     * Postgres' `ILIKE`, with its default escape character `\`. Unlike `LOWER(column) LIKE` a value lowercased here, it
     * applies the column's own casing rules to both sides.
     */
    private class ILikeOp(
        column: Expression<String>,
        pattern: Expression<String>,
    ) : ComparisonOp(column, pattern, "ILIKE")

    private companion object {
        val LIKE_SPECIAL_CHARACTER = Regex("""[\\%_]""")
    }
}
