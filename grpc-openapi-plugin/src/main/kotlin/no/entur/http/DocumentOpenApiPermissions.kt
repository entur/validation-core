package no.entur.http

import org.gradle.api.DefaultTask
import org.gradle.api.Named
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import javax.inject.Inject

/** One OpenAPI spec to document: [target] is [source] with the permissions added. */
abstract class OpenApiPermissionsSpec
    @Inject
    constructor(
        private val specName: String,
    ) : Named {
        @Input
        override fun getName(): String = specName

        @get:InputFile
        @get:PathSensitive(PathSensitivity.NONE)
        abstract val source: RegularFileProperty

        @get:OutputFile
        abstract val target: RegularFileProperty
    }

/** Gradle task that runs [OpenApiPermissionsAugmenter] on every spec at once. */
@CacheableTask
abstract class DocumentOpenApiPermissions : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val routes: RegularFileProperty

    @get:Nested
    abstract val specs: ListProperty<OpenApiPermissionsSpec>

    @get:Input
    abstract val exemptOperations: ListProperty<String>

    @TaskAction
    fun run() {
        val configured = specs.get()
        check(configured.isNotEmpty()) { "openApiPermissions { specs { ... } } registers no spec" }
        val documented =
            OpenApiPermissionsAugmenter.augment(
                configured.associate { it.name to it.source.get().asFile.readText() },
                readRoutes(routes.get().asFile.readText()),
                exemptOperations.get(),
            )
        configured.forEach {
            val target = it.target.get().asFile
            target.parentFile.mkdirs()
            target.writeText(documented.getValue(it.name))
        }
    }

    private fun readRoutes(json: String): List<ControllerRoute> =
        (newOpenApiYaml().load<Any?>(json) as List<*>).map {
            val route = yamlMap(it)
            ControllerRoute(
                route["httpMethod"] as String,
                route["path"] as String,
                route["handler"] as String,
                route["permissions"],
                route["error"] as String?,
            )
        }
}
