package no.entur.http.augmenters

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import no.entur.http.newOpenApiYaml

class OpenApiOperationIdAugmenterTest {
    private fun operationIds(openApiYaml: String): Map<String, Any?> {
        val spec: MutableMap<String, Any?> = newOpenApiYaml().load(openApiYaml)
        OpenApiOperationIdAugmenter().augment(spec)
        @Suppress("UNCHECKED_CAST")
        val paths = spec["paths"] as Map<String, Map<String, Map<String, Any?>>>
        return paths.flatMap { (path, item) -> item.map { (method, op) -> "$method $path" to op["operationId"] } }.toMap()
    }

    @Test
    fun `numbers the operations an additional binding shares an operationId with, in path order`() {
        // As gnostic generates a method with two additional bindings.
        val ids =
            operationIds(
                """
                paths:
                    /things/{id}/versions/{version}:
                        get:
                            operationId: ThingService_GetThing
                    /things/{id}:
                        get:
                            operationId: ThingService_GetThing
                        delete:
                            operationId: ThingService_DeleteThing
                    /things/{id}:latest:
                        get:
                            operationId: ThingService_GetThing
                """.trimIndent(),
            )

        assertEquals(
            mapOf(
                "get /things/{id}/versions/{version}" to "ThingService_GetThing2",
                "get /things/{id}" to "ThingService_GetThing",
                "delete /things/{id}" to "ThingService_DeleteThing",
                "get /things/{id}:latest" to "ThingService_GetThing3",
            ),
            ids,
        )
    }

    @Test
    fun `leaves unique operationIds alone`() {
        val yaml =
            """
            paths:
                /a:
                    get:
                        operationId: S_A
                /b:
                    post:
                        operationId: S_B
            """.trimIndent()

        assertEquals(mapOf("get /a" to "S_A", "post /b" to "S_B"), operationIds(yaml))
    }

    @Test
    fun `refuses a number that is already another operation's id`() {
        assertFailsWith<IllegalStateException> {
            operationIds(
                """
                paths:
                    /a:
                        get:
                            operationId: S_Get
                    /b:
                        get:
                            operationId: S_Get2
                    /c:
                        get:
                            operationId: S_Get
                """.trimIndent(),
            )
        }
    }
}
