package no.entur.http

/** A controller route, as `PermissionRouteReader` in api-utils reports it. */
data class ControllerRoute(
    val httpMethod: String,
    val path: String,
    val handler: String,
    val permissions: Any? = null,
    val error: String? = null,
)

/** Adds `x-entur-permissions` to every operation of one service's OpenAPI specs. */
object OpenApiPermissionsAugmenter {
    private val HTTP_METHODS = setOf("get", "put", "post", "delete", "options", "head", "patch", "trace")

    // Served by api-utils's OpenApiController, which is no service's own code.
    private const val SPEC_ENDPOINT = "GET /v3/api-docs"

    // What PermissionRouteReader reports for a mapping without a method.
    private const val ANY_METHOD = "ANY"

    // A path variable, which may hold a regular expression with braces of its own.
    private val PATH_VARIABLE = Regex("""\{(?:[^{}]|\{[^{}]*\})*\}""")

    private data class Operation(
        val spec: String,
        val name: String,
        val body: MutableMap<String, Any?>,
    )

    /**
     * Returns each of [specs] (name to YAML) with the permissions of the matching [routes], matched
     * on HTTP method and path regardless of what the path variables are called. Comment lines before
     * the first key are kept. [exemptOperations], written `GET /path`, need no route and no
     * permissions.
     *
     * @throws IllegalStateException listing every operation without a route, route without an
     *   operation or with an error, operation in two specs and operation with two routes.
     */
    fun augment(
        specs: Map<String, String>,
        routes: List<ControllerRoute>,
        exemptOperations: Collection<String> = emptyList(),
    ): Map<String, String> {
        val exempt = (exemptOperations + SPEC_ENDPOINT).map { key(it.substringBefore(' '), it.substringAfter(' ')) }.toSet()
        val problems = mutableListOf<String>()
        val documents = specs.mapValues { (_, yaml) -> yamlMap(newOpenApiYaml().load<Any?>(yaml)) }
        val operations = operations(documents).groupBy { key(it.name.substringBefore(' '), it.name.substringAfter(' ')) }
        val routesByKey = expand(routes, operations.keys + exempt).groupBy { key(it.httpMethod, it.path) }

        operations.forEach { (key, found) ->
            val name = found.first().name
            val matches = routesByKey[key].orEmpty()
            if (key !in exempt) {
                if (found.size > 1) problems += "$name is in several specs: ${found.joinToString { it.spec }}"
                if (matches.isEmpty()) problems += "$name (${found.first().spec}) has no controller method"
                if (matches.size > 1) problems += "$name matches several routes: ${matches.joinToString { it.handler }}"
            }
            matches.singleOrNull()?.permissions?.let { permissions ->
                found.forEach { it.body["x-entur-permissions"] = deepCopy(permissions) }
            }
        }
        routesByKey.filterKeys { it !in exempt }.forEach { (key, matches) ->
            matches.forEach { route ->
                val name = "${route.httpMethod} ${route.path} (${route.handler})"
                if (route.error != null) problems += "$name: ${route.error}"
                if (key !in operations) problems += "$name is in none of the specs ${specs.keys.joinToString()}"
            }
        }

        check(problems.isEmpty()) {
            "Cannot document the permissions:\n" + problems.sorted().joinToString("\n") { "  - $it" }
        }
        return documents.mapValues { (name, document) ->
            header(specs.getValue(name)) + newOpenApiYaml().dump(document)
        }
    }

    // A mapping without a method serves all of them: it stands for those of the operations and exemptions
    // at its path that no other route claims. With none, it stays as it is and is reported.
    private fun expand(
        routes: List<ControllerRoute>,
        keys: Set<String>,
    ): List<ControllerRoute> {
        val claimed = routes.map { key(it.httpMethod, it.path) }.toSet()
        return routes.flatMap { route ->
            if (route.httpMethod != ANY_METHOD) return@flatMap listOf(route)
            HTTP_METHODS
                .map { it.uppercase() }
                .filter { key(it, route.path).let { key -> key in keys && key !in claimed } }
                .map { route.copy(httpMethod = it) }
                .ifEmpty { listOf(route) }
        }
    }

    private fun key(
        httpMethod: String,
        path: String,
    ): String = "${httpMethod.uppercase()} ${path.replace(PATH_VARIABLE, "{}")}"

    private fun operations(documents: Map<String, Map<String, Any?>>): List<Operation> =
        documents.flatMap { (spec, document) ->
            yamlMapOrNull(document["paths"]).orEmpty().flatMap { (path, item) ->
                yamlMapOrNull(item).orEmpty().filterKeys { it in HTTP_METHODS }.map { (method, body) ->
                    Operation(spec, "${method.uppercase()} $path", yamlMap(body))
                }
            }
        }

    private fun header(yaml: String): String =
        yaml
            .lineSequence()
            .takeWhile { it.isBlank() || it.startsWith("#") }
            .joinToString("") { "$it\n" }
}
