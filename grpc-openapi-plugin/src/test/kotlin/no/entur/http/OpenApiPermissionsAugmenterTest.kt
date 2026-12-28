package no.entur.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpenApiPermissionsAugmenterTest {
    private val spec =
        """
        # Generated, do not edit.

        openapi: 3.0.3
        paths:
          /things/{thing_id}:
            get:
              operationId: getThing
            delete:
              operationId: deleteThing
          /v3/api-docs:
            get:
              operationId: getApiDocs
        """.trimIndent() + "\n"

    private val permissions = mapOf("value" to mapOf("any" to listOf("a:les", "b:les")))

    private val routes =
        listOf(
            ControllerRoute("GET", "/things/{thingId}", "Things.get", permissions),
            ControllerRoute("DELETE", "/things/{id:[0-9]{3}}", "Things.delete", permissions),
        )

    private fun failure(
        specs: Map<String, String>,
        routes: List<ControllerRoute>,
    ): String = assertFailsWith<IllegalStateException> { OpenApiPermissionsAugmenter.augment(specs, routes) }.message.orEmpty()

    @Test
    fun `merges permissions, keeping the header and writing no anchors`() {
        val result = OpenApiPermissionsAugmenter.augment(mapOf("things" to spec), routes).getValue("things")

        assertTrue(result.startsWith("# Generated, do not edit.\n\nopenapi:"))
        assertFalse("&id" in result)
        val paths = yamlMap(yamlMap(newOpenApiYaml().load<Any?>(result))["paths"])
        val thing = yamlMap(paths["/things/{thing_id}"])
        assertEquals(permissions, yamlMap(thing["get"])["x-entur-permissions"])
        assertEquals(permissions, yamlMap(thing["delete"])["x-entur-permissions"])
        assertFalse("x-entur-permissions" in yamlMap(yamlMap(paths["/v3/api-docs"])["get"]))
        assertEquals(result, OpenApiPermissionsAugmenter.augment(mapOf("things" to result), routes).getValue("things"))
    }

    @Test
    fun `matches a route without a method to the operations no other route claims`() {
        val any = ControllerRoute("ANY", "/things/{id}", "Things.any", mapOf("value" to "c:les"))
        val result =
            OpenApiPermissionsAugmenter.augment(mapOf("things" to spec), listOf(routes.first(), any)).getValue("things")

        val paths = yamlMap(yamlMap(newOpenApiYaml().load<Any?>(result))["paths"])
        val thing = yamlMap(paths["/things/{thing_id}"])
        assertEquals(permissions, yamlMap(thing["get"])["x-entur-permissions"])
        assertEquals(any.permissions, yamlMap(thing["delete"])["x-entur-permissions"])
        assertTrue("ANY /other (Things.any) is in none" in failure(mapOf("things" to spec), routes + any.copy(path = "/other")))
        OpenApiPermissionsAugmenter.augment(mapOf("things" to spec), routes + any.copy(path = "/other"), listOf("GET /other"))
    }

    @Test
    fun `checks routes against all specs together`() {
        val other = "paths:\n  /other:\n    post: {}\n  /v3/api-docs:\n    get: {}\n"
        val result =
            OpenApiPermissionsAugmenter.augment(
                mapOf("things" to spec, "other" to other),
                routes + ControllerRoute("POST", "/other", "Other.post", permissions),
            )

        assertTrue("x-entur-permissions" in result.getValue("other"))
    }

    @Test
    fun `lists every problem at once`() {
        val message =
            failure(
                mapOf("things" to spec, "copy" to "paths:\n  /things/{x}:\n    get: {}\n"),
                listOf(
                    routes.first(),
                    routes.first().copy(handler = "Things.again"),
                    ControllerRoute("PUT", "/extra", "Things.extra", error = "no annotation"),
                ),
            )

        assertTrue("GET /things/{thing_id} is in several specs: things, copy" in message, message)
        assertTrue("matches several routes: Things.get, Things.again" in message, message)
        assertTrue("DELETE /things/{thing_id} (things) has no controller method" in message, message)
        assertTrue("PUT /extra (Things.extra): no annotation" in message, message)
        assertTrue("PUT /extra (Things.extra) is in none of the specs things, copy" in message, message)
    }

    @Test
    fun `lets exempt operations be without route or permissions`() {
        OpenApiPermissionsAugmenter.augment(
            mapOf("things" to spec),
            listOf(routes.first(), ControllerRoute("PUT", "/public/{id}", "Things.public", error = "no annotation")),
            listOf("DELETE /things/{thing_id}", "PUT /public/{publicId}"),
        )
    }
}
