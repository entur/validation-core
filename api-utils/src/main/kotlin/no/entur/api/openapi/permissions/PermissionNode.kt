package no.entur.api.openapi.permissions

internal sealed interface PermissionNode {
    /** The `value` of an `x-entur-permissions` extension: a string, or an `all`/`any` object. */
    fun toValue(): Any

    /**
     * Validates this node and all children.
     *
     * @throws UnresolvablePermissionException if the permission cannot be resolved.
     */
    fun validate()

    data class Leaf(
        val permission: String,
    ) : PermissionNode {
        override fun toValue(): Any = permission

        override fun validate() {
            if (!PATTERN.matches(permission)) {
                throw UnresolvablePermissionException("'$permission' is not an Entur permission:(les|opprett|endre|slett)")
            }
        }
    }

    data class Group(
        val operator: Operator,
        val children: List<PermissionNode>,
    ) : PermissionNode {
        override fun toValue(): Any = mapOf(operator.key to children.map { it.toValue() })

        override fun validate() = children.forEach { it.validate() }
    }

    enum class Operator(
        val key: String,
    ) {
        ALL("all"),
        ANY("any"),
    }

    companion object {
        private val PATTERN = Regex("""[0-9a-zæøå][0-9a-zæøå.\\\-]{0,99}:(les|opprett|endre|slett)""")

        /** Combines [children], flattening nested groups of the same [operator] and dropping duplicates. */
        fun combine(
            operator: Operator,
            children: List<PermissionNode>,
        ): PermissionNode {
            val flat =
                children
                    .flatMap { if (it is Group && it.operator == operator) it.children else listOf(it) }
                    .distinct()
            return flat.singleOrNull() ?: Group(operator, flat)
        }
    }
}
