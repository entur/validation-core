package no.entur.exposed.paging

import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Message
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq

/**
 * [FilterableProperty] for an `int32` field backed by an `EntityID<Int>` column (a database id or
 * foreign key): [equalCondition] parses the right-hand side as an integer id.
 */
class FilterableIntIdProperty<T : Message> internal constructor(
    path: List<FieldDescriptor>,
    /** The column to filter by equality. */
    private val column: Column<EntityID<Int>>,
) : FilterableProperty<T>(path) {
    init {
        require(descriptor.javaType == FieldDescriptor.JavaType.INT) {
            "'$name' is not an int32 field, so it can't be filtered on as an id"
        }
    }

    /**
     * `column = value`, the `=` comparator in a `filter` expression's restriction.
     *
     * @throws IllegalArgumentException if [value] isn't an integer.
     */
    override fun equalCondition(value: String): Op<Boolean> {
        val id = requireNotNull(value.toIntOrNull()) { "Filter field '$name' expects an integer id, got '$value'" }
        return column eq id
    }
}
