package no.entur.http.augmenters

import no.entur.http.yamlMap
import no.entur.http.yamlMapOrNull

/**
 * Makes every `operationId` unique, as OpenAPI requires. gnostic gives each `additional_bindings` entry of a method the
 * method's own `operationId`, so a method bound to two paths has two operations with one id. The first one, in path
 * order, keeps it; the others are numbered from 2 (`Service_Method2`, `Service_Method3`), as grpc-gateway's generator
 * does.
 */
class OpenApiOperationIdAugmenter {
    fun augment(spec: MutableMap<String, Any?>) {
        val paths = yamlMapOrNull(spec["paths"]) ?: return
        val operations =
            paths.keys.sorted().flatMap { path ->
                val pathItem = yamlMapOrNull(paths[path]) ?: return@flatMap emptyList()
                HTTP_METHODS.mapNotNull { method -> yamlMapOrNull(pathItem[method])?.let { Triple(path, method, it) } }
            }
        val taken = operations.mapNotNull { (_, _, operation) -> operation["operationId"] as? String }.toMutableSet()
        val seen = mutableMapOf<String, Int>()
        for ((path, method, operation) in operations) {
            val id = operation["operationId"] as? String ?: continue
            val count = seen.merge(id, 1, Int::plus)!!
            if (count > 1) {
                val numbered = "$id$count"
                check(taken.add(numbered)) {
                    "operationId '$numbered' for $method $path collides with an existing operationId in the generated spec"
                }
                yamlMap(operation)["operationId"] = numbered
            }
        }
    }

    private companion object {
        val HTTP_METHODS = listOf("get", "put", "post", "delete", "options", "head", "patch", "trace")
    }
}
