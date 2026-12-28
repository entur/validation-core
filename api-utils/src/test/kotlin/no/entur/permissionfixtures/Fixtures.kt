// Outside no.entur.api, so TestApplication's component scan doesn't pick these up.
@file:Suppress("unused", "UNUSED_PARAMETER")

package no.entur.permissionfixtures

import no.entur.api.openapi.permissions.EnturPermissions
import no.entur.api.openapi.permissions.EnturPermissionsValue
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.bind.annotation.RestController

@Component
class Authorization {
    @EnturPermissions(EnturPermissionsValue("{operation}:{access}"), description = "Or as the owner, to {access}.")
    fun forOwner(
        operation: String,
        id: String,
        access: String,
    ): Boolean = true

    @EnturPermissions(
        EnturPermissionsValue(
            any = [
                EnturPermissionsValue("{operation}:les"),
                EnturPermissionsValue(all = [EnturPermissionsValue("rules:les"), EnturPermissionsValue("areas:les")]),
            ],
        ),
    )
    fun canRead(operation: String): Boolean = true

    fun undocumented(id: String): Boolean = true
}

@RestController
@RequestMapping("/things")
class ThingController {
    @GetMapping
    @PreAuthorize("hasPermission('things', 'LES')")
    suspend fun list(): String = ""

    @GetMapping("/{id}", path = [])
    @PreAuthorize("hasPermission(#id, 'things#thing', 'les')")
    fun get(id: String): String = ""

    @RequestMapping(path = ["/a", "/b"], method = [RequestMethod.PUT, RequestMethod.PATCH])
    @PreAuthorize("(hasPermission('a', 'endre') and hasPermission('b', 'endre')) and hasPermission('a', 'endre')")
    fun update(): String = ""

    @DeleteMapping(path = ["/{id}"])
    @PreAuthorize("hasPermission('a', 'slett') or (hasPermission('b', 'slett') or @authorization.forOwner('things', #id, 'slett'))")
    fun delete(id: String): String = ""

    @PostMapping
    @PreAuthorize("@authorization.forOwner('things', #id, 'opprett')")
    @EnturPermissions(description = "Overridden.")
    fun create(id: String): String = ""

    @PostMapping("/own")
    @PreAuthorize("isAuthenticated()")
    @EnturPermissions(EnturPermissionsValue("things:endre"))
    fun ownValue(): String = ""

    @GetMapping("/read")
    @PreAuthorize("@authorization.canRead('things')")
    fun read(): String = ""
}

@RestController
@RequestMapping("/slashed/")
class SlashController {
    @GetMapping
    @PreAuthorize("hasPermission('things', 'les')")
    fun list(): String = ""

    @RequestMapping("any")
    @PreAuthorize("@javaAuthorization.literal(#id)")
    fun any(id: String): String = ""

    @GetMapping("java")
    @PreAuthorize("@javaAuthorization.placeholder('things')")
    fun placeholder(): String = ""
}

@RestController
@PreAuthorize("hasPermission('classes', 'les')")
class ClassLevelController {
    @GetMapping("classes")
    fun list(): String = ""
}

@RestController
@RequestMapping("/errors")
class ErrorController {
    @GetMapping("/none")
    fun none(): String = ""

    @GetMapping("/unsupported")
    @PreAuthorize("hasPermission('a', 'les') and hasRole('partner')")
    fun unsupported(): String = ""

    @GetMapping("/variable")
    @PreAuthorize("hasPermission(#operation, 'les')")
    fun variable(operation: String): String = ""

    @GetMapping("/undocumented")
    @PreAuthorize("@authorization.undocumented('x')")
    fun undocumented(): String = ""

    @GetMapping("/unknown-bean")
    @PreAuthorize("@missing.check('x')")
    fun unknownBean(): String = ""

    @GetMapping("/unfilled")
    @PreAuthorize("@authorization.forOwner(#id, #id, 'les')")
    fun unfilled(id: String): String = ""

    @GetMapping("/access")
    @PreAuthorize("hasPermission('a', 'read')")
    fun access(): String = ""
}
