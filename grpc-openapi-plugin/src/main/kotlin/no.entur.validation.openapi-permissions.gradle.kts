/**
 * Convention plugin that writes `x-entur-permissions` into a service's OpenAPI specs, from the
 * `@PreAuthorize` and `@EnturPermissions` annotations on its controllers.
 *
 * The service needs `no.entur.validation:api-utils` on its runtime classpath, which holds the reader,
 * and an `openApiPermissions { }` block naming its base package and specs. `processResources` depends
 * on the documentation, so every build rewrites the targets.
 */

import no.entur.http.DocumentOpenApiPermissions
import no.entur.http.OpenApiPermissionsSpec

plugins {
    java
}

interface OpenApiPermissionsExtension {
    // Where the controllers and the beans their @PreAuthorize expressions call are, e.g. "no.entur.kittum".
    val basePackage: Property<String>

    // All of them together must cover every route, and no operation may be in two.
    val specs: NamedDomainObjectContainer<OpenApiPermissionsSpec>

    // "GET /path" operations and routes that need no permissions. GET /v3/api-docs is always one.
    val exemptOperations: ListProperty<String>
}

val openApiPermissions = extensions.create<OpenApiPermissionsExtension>("openApiPermissions")

val extractOpenApiPermissions =
    tasks.register<JavaExec>("extractOpenApiPermissions") {
        description = "Reads the permissions each controller route requires from the compiled annotations."
        group = "documentation"
        val main = sourceSets["main"]
        // Not main.output or main.runtimeClasspath: their resources directory would make a cycle with
        // processResources, which depends on the documented specs.
        classpath = files(main.output.classesDirs, configurations[main.runtimeClasspathConfigurationName])
        mainClass = "no.entur.api.openapi.permissions.PermissionRouteReaderKt"
        val output = layout.buildDirectory.file("openapi-permissions/routes.json")
        outputs.file(output).withPropertyName("routes")
        outputs.cacheIf { true }
        val basePackage = openApiPermissions.basePackage
        inputs.property("basePackage", basePackage)
        argumentProviders.add(CommandLineArgumentProvider { listOf(basePackage.get(), output.get().asFile.absolutePath) })
    }

val documentOpenApiPermissions =
    tasks.register<DocumentOpenApiPermissions>("documentOpenApiPermissions") {
        description = "Writes x-entur-permissions into the OpenAPI specs."
        group = "documentation"
        dependsOn(extractOpenApiPermissions)
        routes = layout.buildDirectory.file("openapi-permissions/routes.json")
        specs = provider { openApiPermissions.specs.toList() }
        exemptOperations = openApiPermissions.exemptOperations
    }

tasks.named("processResources") { dependsOn(documentOpenApiPermissions) }

// With grpc-openapi in the same project, the documented spec is made from augmentOpenApi's output and committed by
// copyOpenApiSpec. Ordered here, so it holds even for a source and specSource given as plain paths.
pluginManager.withPlugin("no.entur.validation.grpc-openapi") {
    documentOpenApiPermissions.configure { dependsOn("augmentOpenApi") }
    tasks.named("copyOpenApiSpec") { dependsOn(documentOpenApiPermissions) }
}
