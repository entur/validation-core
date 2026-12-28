package no.entur.api.openapi.permissions

import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition
import org.springframework.beans.factory.support.SimpleBeanDefinitionRegistry
import org.springframework.context.annotation.AnnotationBeanNameGenerator
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.type.classreading.MetadataReader
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.stereotype.Component
import org.springframework.stereotype.Controller
import org.springframework.util.ReflectionUtils
import org.springframework.web.bind.annotation.RequestMapping
import tools.jackson.databind.json.JsonMapper
import java.io.File
import java.lang.reflect.Method

/** One HTTP method and path of a controller method, with either its [permissions] or the [error] resolving them. */
data class PermissionRoute(
    val httpMethod: String,
    val path: String,
    val handler: String,
    val permissions: Map<String, Any>? = null,
    val error: String? = null,
)

/**
 * Finds every controller route under a package and resolves the permissions it requires, without
 * starting an application context.
 */
class PermissionRouteReader(
    private val classLoader: ClassLoader = Thread.currentThread().contextClassLoader,
) {
    /**
     * The routes of the controllers in [basePackage] and below, sorted by path and HTTP method.
     *
     * @throws IllegalStateException if there are none.
     */
    fun read(basePackage: String): List<PermissionRoute> {
        val components = components(basePackage)
        val resolver = PermissionResolver(components)
        val routes =
            components.values
                .filter { AnnotatedElementUtils.hasAnnotation(it, Controller::class.java) }
                .flatMap { routes(it, resolver) }
                .sortedWith(compareBy({ it.path }, { it.httpMethod }))
        check(routes.isNotEmpty()) { "No controller routes found in package '$basePackage'" }
        return routes
    }

    private fun components(basePackage: String): Map<String, Class<*>> {
        val filter = AnnotationTypeFilter(Component::class.java)
        val scanner =
            object : ClassPathScanningCandidateComponentProvider(false) {
                // Ignores @Profile and @Conditional: a conditional controller still needs documenting.
                override fun isCandidateComponent(metadataReader: MetadataReader): Boolean =
                    filter.match(metadataReader, metadataReaderFactory)
            }
        scanner.resourceLoader = DefaultResourceLoader(classLoader)
        val registry = SimpleBeanDefinitionRegistry()
        return scanner.findCandidateComponents(basePackage).associate { definition ->
            check(definition is AnnotatedBeanDefinition)
            val name = AnnotationBeanNameGenerator.INSTANCE.generateBeanName(definition, registry)
            name to Class.forName(definition.beanClassName, false, classLoader)
        }
    }

    private fun routes(
        controller: Class<*>,
        resolver: PermissionResolver,
    ): List<PermissionRoute> {
        val classMapping = AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping::class.java)
        return ReflectionUtils
            .getUniqueDeclaredMethods(controller)
            .filterNot { it.isSynthetic || it.isBridge }
            .flatMap { method -> routes(controller, method, classMapping, resolver) }
    }

    private fun routes(
        controller: Class<*>,
        method: Method,
        classMapping: RequestMapping?,
        resolver: PermissionResolver,
    ): List<PermissionRoute> {
        val mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping::class.java) ?: return emptyList()
        val handler = "${controller.name}.${method.name}"
        val prefixes =
            classMapping
                ?.path
                ?.toList()
                .orEmpty()
                .ifEmpty { listOf("") }
        val suffixes = mapping.path.toList().ifEmpty { listOf("") }
        val httpMethods = (classMapping?.method?.toList().orEmpty() + mapping.method.toList()).map { it.name }.distinct()
        val result = runCatching { resolver.resolve(controller, method) }
        val error =
            result.exceptionOrNull()?.let {
                if (it is UnresolvablePermissionException) it.message else it.toString()
            }
        return prefixes.flatMap { prefix ->
            suffixes.flatMap { suffix ->
                val path = join(prefix, suffix)
                httpMethods.ifEmpty { listOf("ANY") }.map {
                    PermissionRoute(it, path, handler, result.getOrNull(), error)
                }
            }
        }
    }

    private fun join(
        prefix: String,
        suffix: String,
    ): String {
        // Without a suffix, Spring maps the prefix as written, trailing slash included.
        if (suffix.isEmpty()) return "/${prefix.removePrefix("/")}"
        val start = prefix.trim('/').let { if (it.isEmpty()) "" else "/$it" }
        return "$start/${suffix.removePrefix("/")}"
    }
}

/** Writes the routes of the package `args[0]` to the JSON file `args[1]`. */
fun main(args: Array<String>) {
    require(args.size == 2) { "Usage: <base package> <output file>" }
    val (basePackage, output) = args
    val routes =
        PermissionRouteReader().read(basePackage).map { route ->
            buildMap {
                put("httpMethod", route.httpMethod)
                put("path", route.path)
                put("handler", route.handler)
                route.permissions?.let { put("permissions", it) }
                route.error?.let { put("error", it) }
            }
        }
    File(output).apply { parentFile?.mkdirs() }.writeText(JsonMapper.builder().build().writeValueAsString(routes) + "\n")
}
