package no.entur.api.openapi.permissions

/**
 * Documents the permissions an operation requires, as `x-entur-permissions` in the OpenAPI spec.
 *
 * Goes on a controller method, or on the authorization method a `@PreAuthorize` expression calls
 * (`@bean.method(...)`). On an authorization method, `{name}` in a leaf or in [description] is
 * replaced by the string literal the expression passes for the parameter `name`. On a controller
 * method, a [description] replaces the one from the authorization method, with or without a [value].
 *
 * A `hasPermission(...)` check needs no annotation:
 *
 * ```
 * @PreAuthorize("hasPermission('validation-jobs', 'les')") // value: validation-jobs:les
 * ```
 *
 * On an authorization method, with placeholders:
 *
 * ```
 * @EnturPermissions(
 *     EnturPermissionsValue("{operation}:{access}"),
 *     description = "Or a capability connected to the owner, held at {access}.",
 * )
 * fun forOwner(authentication: Authentication, operation: String, ownerId: Int, access: String): Mono<Boolean>
 *
 * // value: validation-rules:opprett
 * @PreAuthorize("@ownerAuthorization.forOwner(authentication, 'validation-rules', #request.owner, 'opprett')")
 * ```
 *
 * On a controller method that checks access in code:
 *
 * ```
 * @EnturPermissions(EnturPermissionsValue("validation-rules:endre"))
 * suspend fun changeStatus(authentication: Authentication, id: Int)
 * ```
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION)
annotation class EnturPermissions(
    val value: EnturPermissionsValue = EnturPermissionsValue(),
    val description: String = "",
)

/**
 * One permission (`resource:access`), or [all] or [any] of several. Set only one of the three.
 *
 * The access is `les`, `opprett`, `endre` or `slett`. [all] and [any] nest:
 *
 * ```
 * EnturPermissionsValue("validation-rules:les")
 *
 * EnturPermissionsValue(
 *     all = [EnturPermissionsValue("validation-rule-sets:slett"), EnturPermissionsValue("validation-rules:slett")],
 * )
 *
 * EnturPermissionsValue(
 *     any = [
 *         EnturPermissionsValue("validation-owners:les"),
 *         EnturPermissionsValue(
 *             all = [EnturPermissionsValue("validation-rules:les"), EnturPermissionsValue("validation-areas:les")],
 *         ),
 *     ],
 * )
 * ```
 */
@Retention(AnnotationRetention.RUNTIME)
annotation class EnturPermissionsValue(
    val value: String = "",
    val all: Array<EnturPermissionsValue> = [],
    val any: Array<EnturPermissionsValue> = [],
)
