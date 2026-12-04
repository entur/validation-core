package no.entur.exposed.paging

import com.google.protobuf.Descriptors
import com.google.protobuf.Message
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull

/**
 * [FilterableProperty] for an `optional bool` column: [equalCondition] accepts only the
 * literal values `"true"`, `"false"` and `"null"`.
 */
class FilterableNullableBoolProperty<T : Message> internal constructor(
    path: List<Descriptors.FieldDescriptor>,
    /** The column to filter by equality. */
    private val column: Column<Boolean?>,
) : FilterableProperty<T>(path) {
    init {
        require(descriptor.javaType == Descriptors.FieldDescriptor.JavaType.BOOLEAN) {
            "'$name' is not a bool field, so it can't be filtered on as one"
        }
    }

    /** The leaf field's proto enum's own declared values, the only ones [equalCondition] accepts. */
    private val allowedValues: Set<String> = setOf("true", "false", "null")

    override fun equalCondition(value: String): Op<Boolean> {
        require(value in allowedValues) { "Unsupported value '$value' for filter field '$name': expected one of $allowedValues" }
        return if (value == "null") column.isNull() else column eq value.toBooleanStrict()
    }
}
