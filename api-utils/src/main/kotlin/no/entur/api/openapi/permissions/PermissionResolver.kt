package no.entur.api.openapi.permissions

import no.entur.api.openapi.permissions.PermissionNode.Operator
import org.springframework.core.DefaultParameterNameDiscoverer
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.core.annotation.AnnotationUtils
import org.springframework.expression.spel.SpelNode
import org.springframework.expression.spel.ast.BeanReference
import org.springframework.expression.spel.ast.CompoundExpression
import org.springframework.expression.spel.ast.MethodReference
import org.springframework.expression.spel.ast.OpAnd
import org.springframework.expression.spel.ast.OpOr
import org.springframework.expression.spel.ast.StringLiteral
import org.springframework.expression.spel.standard.SpelExpressionParser
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.util.ReflectionUtils
import java.lang.reflect.Method

/** A permission requirement that cannot be documented, with the reason as its message. */
internal class UnresolvablePermissionException(
    message: String,
) : RuntimeException(message)

/** Resolves a controller method's `x-entur-permissions` extension from its annotations. */
internal class PermissionResolver(
    private val beans: Map<String, Class<*>>,
) {
    private val parser = SpelExpressionParser()
    private val parameterNames = DefaultParameterNameDiscoverer()

    private data class Resolved(
        val node: PermissionNode,
        val descriptions: List<String> = emptyList(),
    )

    /**
     * The extension for [method] on [controller].
     *
     * @throws UnresolvablePermissionException if any part of the requirement is not understood.
     */
    fun resolve(
        controller: Class<*>,
        method: Method,
    ): Map<String, Any> {
        val own = AnnotationUtils.findAnnotation(method, EnturPermissions::class.java)
        val resolved =
            if (own != null && !own.value.isEmpty()) {
                Resolved(own.value.toNode())
            } else {
                val preAuthorize =
                    AnnotatedElementUtils.findMergedAnnotation(method, PreAuthorize::class.java)
                        ?: AnnotatedElementUtils.findMergedAnnotation(controller, PreAuthorize::class.java)
                        ?: fail("no @PreAuthorize or @EnturPermissions")
                resolve(parser.parseRaw(preAuthorize.value).ast)
            }
        resolved.node.validate()
        val description =
            own?.description?.takeIf { it.isNotBlank() }
                ?: resolved.descriptions.distinct().joinToString(" ")
        return buildMap {
            put("value", resolved.node.toValue())
            if (description.isNotEmpty()) put("description", description)
        }
    }

    private fun resolve(node: SpelNode): Resolved =
        when (node) {
            is OpAnd -> combine(Operator.ALL, node)
            is OpOr -> combine(Operator.ANY, node)
            is MethodReference if node.name == "hasPermission" -> hasPermission(node)
            is CompoundExpression if node.childCount == 2 -> beanCall(node)
            else -> unsupported(node)
        }

    private fun combine(
        operator: Operator,
        node: SpelNode,
    ): Resolved {
        val children = (0 until node.childCount).map { resolve(node.getChild(it)) }
        return Resolved(PermissionNode.combine(operator, children.map { it.node }), children.flatMap { it.descriptions })
    }

    private fun hasPermission(node: MethodReference): Resolved {
        // hasPermission(operation, access), or hasPermission(target, 'operation#...', access).
        val operationIndex =
            when (node.childCount) {
                2 -> 0
                3 -> 1
                else -> unsupported(node)
            }
        val operation = literal(node.getChild(operationIndex))?.substringBefore('#') ?: unsupported(node)
        val access = literal(node.getChild(node.childCount - 1)) ?: unsupported(node)
        return Resolved(PermissionNode.Leaf("$operation:${access.lowercase()}"))
    }

    private fun beanCall(node: CompoundExpression): Resolved {
        val bean = node.getChild(0) as? BeanReference ?: unsupported(node)
        val call = node.getChild(1) as? MethodReference ?: unsupported(node)
        val beanName = bean.toStringAST().removePrefix("@").removeSurrounding("'")
        val beanClass = beans[beanName] ?: fail("no component named '$beanName'")
        val methodName = "${beanClass.simpleName}.${call.name}"
        val candidates =
            ReflectionUtils
                .getUniqueDeclaredMethods(beanClass)
                .filter { it.name == call.name && it.parameterCount == call.childCount && !it.isSynthetic && !it.isBridge }
        val method =
            candidates.singleOrNull()
                ?: fail("${candidates.size} methods $methodName take ${call.childCount} arguments")
        val annotation =
            AnnotationUtils
                .findAnnotation(method, EnturPermissions::class.java)
                ?.takeUnless { it.value.isEmpty() }
                ?: fail("$methodName has no @EnturPermissions with a value")
        // Java compiled without -parameters has no names, which only placeholders need.
        val names = parameterNames.getParameterNames(method)
        if (names == null && (annotation.value.templates() + annotation.description).any { '{' in it }) {
            fail("unknown parameter names of $methodName")
        }
        val arguments =
            names
                .orEmpty()
                .mapIndexedNotNull { index, name -> literal(call.getChild(index))?.let { name.orEmpty() to it } }
                .toMap()
        val description = annotation.description.fill(arguments)
        return Resolved(annotation.value.toNode(arguments), listOfNotNull(description.takeIf { it.isNotBlank() }))
    }

    private fun EnturPermissionsValue.isEmpty() = value.isEmpty() && all.isEmpty() && any.isEmpty()

    private fun EnturPermissionsValue.templates(): List<String> =
        listOf(value) + all.flatMap { it.templates() } + any.flatMap { it.templates() }

    private fun EnturPermissionsValue.toNode(arguments: Map<String, String> = emptyMap()): PermissionNode {
        if (listOf(value.isNotEmpty(), all.isNotEmpty(), any.isNotEmpty()).count { it } != 1) {
            fail("an @EnturPermissionsValue must set exactly one of value, all and any")
        }
        return when {
            all.isNotEmpty() -> PermissionNode.combine(Operator.ALL, all.map { it.toNode(arguments) })
            any.isNotEmpty() -> PermissionNode.combine(Operator.ANY, any.map { it.toNode(arguments) })
            else -> PermissionNode.Leaf(value.fill(arguments))
        }
    }

    private fun String.fill(arguments: Map<String, String>): String =
        arguments.entries.fold(this) { text, (name, value) -> text.replace("{$name}", value) }

    private fun literal(node: SpelNode): String? = (node as? StringLiteral)?.literalValue?.value as? String

    private fun unsupported(node: SpelNode): Nothing = fail("unsupported expression '${node.toStringAST()}'")

    private fun fail(message: String): Nothing = throw UnresolvablePermissionException(message)
}
