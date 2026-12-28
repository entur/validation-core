package no.entur.api.openapi.permissions

import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PermissionRouteReaderTest {
    private val routes =
        PermissionRouteReader()
            .read("no.entur.permissionfixtures")
            .associateBy { "${it.httpMethod} ${it.path}" }

    private fun permissions(operation: String) = routes.getValue(operation).also { assertNull(it.error) }.permissions

    private fun error(operation: String) =
        routes
            .getValue(operation)
            .also { assertNull(it.permissions) }
            .error
            .orEmpty()

    @Test
    fun `reads hasPermission in both forms, on suspend functions and class level`() {
        assertEquals(mapOf("value" to "things:les"), permissions("GET /things"))
        assertEquals(mapOf("value" to "things:les"), permissions("GET /things/{id}"))
        assertEquals(mapOf("value" to "classes:les"), permissions("GET /classes"))
    }

    @Test
    fun `emits every path and HTTP method, flattening and deduplicating and`() {
        val expected = mapOf("value" to mapOf("all" to listOf("a:endre", "b:endre")))
        listOf("PUT /things/a", "PUT /things/b", "PATCH /things/a", "PATCH /things/b").forEach {
            assertEquals(expected, permissions(it))
        }
    }

    @Test
    fun `combines or with a bean call and its description`() {
        assertEquals(
            mapOf(
                "value" to mapOf("any" to listOf("a:slett", "b:slett", "things:slett")),
                "description" to "Or as the owner, to slett.",
            ),
            permissions("DELETE /things/{id}"),
        )
    }

    @Test
    fun `reads nested any and all from an authorization method`() {
        assertEquals(
            mapOf("value" to mapOf("any" to listOf("things:les", mapOf("all" to listOf("rules:les", "areas:les"))))),
            permissions("GET /things/read"),
        )
    }

    @Test
    fun `lets the controller method override description and value`() {
        assertEquals(mapOf("value" to "things:opprett", "description" to "Overridden."), permissions("POST /things"))
        assertEquals(mapOf("value" to "things:endre"), permissions("POST /things/own"))
    }

    @Test
    fun `keeps the trailing slash of a mapping without a suffix`() {
        assertEquals(mapOf("value" to "things:les"), permissions("GET /slashed/"))
    }

    @Test
    fun `needs parameter names only for placeholders`() {
        assertEquals(mapOf("value" to "things:les"), permissions("ANY /slashed/any"))
        assertEquals("unknown parameter names of JavaAuthorization.placeholder", error("GET /slashed/java"))
    }

    @Test
    fun `reports what it cannot document`() {
        assertEquals("no @PreAuthorize or @EnturPermissions", error("GET /errors/none"))
        assertTrue("hasRole" in error("GET /errors/unsupported"))
        assertTrue("unsupported expression" in error("GET /errors/variable"))
        assertTrue("Authorization.undocumented has no @EnturPermissions" in error("GET /errors/undocumented"))
        assertEquals("no component named 'missing'", error("GET /errors/unknown-bean"))
        assertTrue("{operation}:les" in error("GET /errors/unfilled"))
        assertTrue("a:read" in error("GET /errors/access"))
    }

    @Test
    fun `fails on a package without routes`() {
        assertFailsWith<IllegalStateException> { PermissionRouteReader().read("no.entur.nothing") }
    }

    @Test
    fun `writes JSON`(
        @TempDir directory: File,
    ) {
        val output = directory.resolve("out/routes.json")
        main(arrayOf("no.entur.permissionfixtures", output.path))
        assertTrue(""""handler":"no.entur.permissionfixtures.ClassLevelController.list"""" in output.readText())
    }
}
