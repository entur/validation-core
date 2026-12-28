package no.entur.permissionfixtures;

import no.entur.api.openapi.permissions.EnturPermissions;
import no.entur.api.openapi.permissions.EnturPermissionsValue;
import org.springframework.stereotype.Component;

/** Compiled without {@code -parameters}, so its parameter names are unknown. */
@Component
public class JavaAuthorization {
    @EnturPermissions(value = @EnturPermissionsValue(value = "things:les"))
    public boolean literal(String id) {
        return true;
    }

    @EnturPermissions(value = @EnturPermissionsValue(value = "{operation}:les"))
    public boolean placeholder(String operation) {
        return true;
    }
}
