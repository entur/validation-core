package no.entur.exposed.paging

import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Message
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.LikePattern
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.lowerCase

/**
 * [FilterableProperty] for a singular string column whose `=` ignores case and takes `*` as a wildcard for any text,
 * none included: `"*journey*"` is "contains", `"journey*"` is "starts with". Without a `*` the whole value must match.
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
                segment.lowercase().replace(LIKE_SPECIAL_CHARACTER) { "$LIKE_ESCAPE${it.value}" }
            }
        return column.lowerCase() like LikePattern(pattern, LIKE_ESCAPE)
    }

    private companion object {
        const val LIKE_ESCAPE = '\\'
        val LIKE_SPECIAL_CHARACTER = Regex("""[\\%_]""")
    }
}
