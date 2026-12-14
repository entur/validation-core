package no.entur.exposed.paging

import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Message
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import java.util.Collections

/**
 * An id field plus the direction [PagingSupport.parseOrderBy] defaults it to when the client's own `order_by` doesn't
 * name it.
 */
data class IdOrder<T : Message>(
    val property: Orderable<T>,
    val ascending: Boolean = true,
)

/**
 * The `order_by`-able properties of one paginated resource, for [PagingSupport]:
 * ```
 * SortableProperties.builder<ValidationRule>(ValidationRule.getDescriptor())
 *     .id("id", ValidationRuleTable.id)
 *     .field("area", ValidationRuleTable.areaId)
 *     .fieldNullsLast("nullable", ValidationRuleTable.nullable)
 *     .oneofKind("ruleKind", "rule", ValidationRuleTable.ruleKind)
 *     .build()
 * ```
 * The last line is for a `oneof`'s own case, e.g. which variant of `ValidationRule`'s `rule` oneof
 * (`xsd_rule`/`xpath_rule`/`sql_rule`) is set - see [Builder.oneofKind].
 */
class SortableProperties<T : Message> internal constructor(
    /** The resource's id properties, appended as the tie-break by [PagingSupport.parseOrderBy], each in its own declared direction. */
    val ids: List<IdOrder<T>>,
    private val fields: List<Orderable<T>>,
) {
    /** Whether [name] is a known `order_by` property name. */
    operator fun contains(name: String): Boolean = (ids.asSequence().map { it.property } + fields).any { it.name == name }

    /** The property with the `order_by` name [name]. */
    fun byName(name: String): Orderable<T> =
        requireNotNull((ids.asSequence().map { it.property } + fields).find { it.name == name }) { "Unsupported order_by field: $name" }

    /**
     * Fluent builder for [SortableProperties]. [id] and [field] take the same column shapes and differ only in which
     * list they add to - each has an `EntityID` overload and a plain-[Comparable] one, picked by [column]'s type.
     *
     * `name` is the proto's snake_case field name, not the JSON name, optionally a dotted path into singular
     * sub-messages (`"statistics.last_progress_received_at"`).
     */
    class Builder<T : Message> internal constructor(
        private val descriptor: Descriptor,
    ) {
        private val ids = mutableListOf<IdOrder<T>>()
        private val fields = mutableListOf<Orderable<T>>()

        /**
         * An `EntityID` column that is (part of) this resource's id. [ascending] is the direction
         * [PagingSupport.parseOrderBy] appends it in when the client's own `order_by` doesn't name it.
         * [decode] is for a column type the field type doesn't imply, e.g. a `string` field backed by
         * a native UUID column (`Uuid::parse`).
         */
        fun <V : Comparable<V>> id(
            name: String,
            column: Column<EntityID<V>>,
            ascending: Boolean = true,
            decode: ((String) -> V)? = null,
        ): Builder<T> = apply { ids += IdOrder(SortableEntityIdProperty.create(pathNamed(name), column, decode), ascending) }

        /**
         * A plain (non-`EntityID`) column that is (part of) this resource's id. [ascending] is the direction
         * [PagingSupport.parseOrderBy] appends it in when the client's own `order_by` doesn't name it.
         * [decode] is for a column type the field type doesn't imply.
         */
        @JvmName("idComparable")
        fun <V : Comparable<V>> id(
            name: String,
            column: Column<V>,
            ascending: Boolean = true,
            decode: ((String) -> V)? = null,
        ): Builder<T> = apply { ids += IdOrder(SortableComparableProperty.create(pathNamed(name), column, decode), ascending) }

        /** An `EntityID` column that isn't part of this resource's id, e.g. a foreign key. */
        @JvmName("fieldEntityId")
        fun <V : Comparable<V>> field(
            name: String,
            column: Column<EntityID<V>>,
            decode: ((String) -> V)? = null,
        ): Builder<T> = apply { fields += SortableEntityIdProperty.create(pathNamed(name), column, decode) }

        /** A plain (non-`EntityID`) column that isn't part of this resource's id. [decode] works as in [id]. */
        fun <V : Comparable<V>> field(
            name: String,
            column: Column<V>,
            decode: ((String) -> V)? = null,
        ): Builder<T> = apply { fields += SortableComparableProperty.create(pathNamed(name), column, decode) }

        /** A `bytes` field's column. */
        @JvmName("fieldBytes")
        fun field(
            name: String,
            column: Column<ByteArray>,
        ): Builder<T> = apply { fields += SortableBytesProperty.create(pathNamed(name), column) }

        /** An `optional` field whose absent values sort first in both directions. */
        fun <V : Comparable<V>> fieldNullsFirst(
            name: String,
            column: Column<V?>,
        ): Builder<T> = apply { fields += SortableNullableProperty.create(pathNamed(name), column, NullsOrder.FIRST) }

        /** An `optional` field whose absent values sort last in both directions. */
        fun <V : Comparable<V>> fieldNullsLast(
            name: String,
            column: Column<V?>,
        ): Builder<T> = apply { fields += SortableNullableProperty.create(pathNamed(name), column, NullsOrder.LAST) }

        /**
         * A `oneof`'s case, stored as [column] - e.g. which variant of a oneof-typed resource is set,
         * the way [no.entur.proto.oneof.OneofSerialization] persists it. Unlike [field], [name] is the
         * client-facing `order_by` name directly (there's no proto field to derive a JSON name from), and
         * [oneofFieldName] is the oneof's own proto name.
         */
        fun oneofKind(
            name: String,
            oneofFieldName: String,
            column: Column<String>,
        ): Builder<T> =
            apply {
                val oneof =
                    requireNotNull(descriptor.oneofs.find { it.name == oneofFieldName }) {
                        "Unknown oneof '$oneofFieldName' on ${descriptor.fullName}"
                    }
                fields += SortableOneofKindProperty(name, column, oneof)
            }

        /** The finished, immutable [SortableProperties]. */
        fun build(): SortableProperties<T> =
            SortableProperties(
                Collections.unmodifiableList(ids.toList()),
                Collections.unmodifiableList(fields.toList()),
            )

        /** The proto fields along [name]'s dotted path, from the resource's message down to the leaf. */
        private fun pathNamed(name: String): List<FieldDescriptor> = pathNamed(descriptor, name.split("."), name)

        /** The recursive step behind [pathNamed]'s other overload. */
        private fun pathNamed(
            owner: Descriptor,
            remaining: List<String>,
            name: String,
        ): List<FieldDescriptor> {
            val segment = remaining.first()
            val field = requireNotNull(owner.findFieldByName(segment)) { "Unknown proto field '$segment' on ${owner.fullName}" }
            val rest = remaining.drop(1)
            if (rest.isEmpty()) return listOf(field)
            require(field.javaType == FieldDescriptor.JavaType.MESSAGE) {
                "'$segment' on ${owner.fullName} is not a message field, so '$name' can't nest through it"
            }
            return listOf(field) + pathNamed(field.messageType, rest, name)
        }
    }

    companion object {
        /** Starts building the [SortableProperties] for messages described by [descriptor]. */
        fun <T : Message> builder(descriptor: Descriptor): Builder<T> = Builder(descriptor)
    }
}
