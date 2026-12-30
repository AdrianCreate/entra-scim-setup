package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.config.EntraProperties;
import com.adrian.entrascimsetup.graph.MicrosoftGraphClient;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Reads apps and templates from Graph. Each method is one GET without retries; callers add those.
 *
 * <p>An enterprise app consists of two objects with the same appId: the application (its definition)
 * and the service principal (its presence in this tenant).
 */
@Component
public class EnterpriseAppDirectory {

    private final MicrosoftGraphClient graph;
    private final EntraProperties entra;

    EnterpriseAppDirectory(MicrosoftGraphClient graph, EntraProperties entra) {
        this.graph = graph;
        this.entra = entra;
    }

    record Application(String id, String appId, String displayName) {
    }

    record ServicePrincipal(String id, String appId, String displayName, List<AppRole> appRoles) {
    }

    private record Applications(List<Application> value) {
    }

    private record ServicePrincipals(List<ServicePrincipal> value) {
    }

    /** Read by ID, because that is how Microsoft documents this template. */
    public ApplicationTemplate getNonGalleryTemplate() {
        return graph.get("/applicationTemplates/{id}", ApplicationTemplate.class, entra.nonGalleryTemplateId());
    }

    /** Graph ignores upper and lower case here, so callers must compare the returned names themselves. */
    List<ServicePrincipal> findServicePrincipals(String displayName) {
        ServicePrincipals page = graph.get(
                "/servicePrincipals?$filter=displayName eq '{name}'&$select=id,appId,displayName,appRoles",
                ServicePrincipals.class, escapeQuotes(displayName));
        return requireList(page == null ? null : page.value());
    }

    /** See {@link #findServicePrincipals}. */
    List<Application> findApplications(String displayName) {
        Applications page = graph.get(
                "/applications?$filter=displayName eq '{name}'&$select=id,appId,displayName",
                Applications.class, escapeQuotes(displayName));
        return requireList(page == null ? null : page.value());
    }

    ServicePrincipal getServicePrincipal(String id) {
        return graph.get("/servicePrincipals/{id}?$select=id,appId,displayName,appRoles", ServicePrincipal.class, id);
    }

    Application getApplicationByAppId(String appId) {
        return graph.get("/applications(appId='{appId}')?$select=id,appId,displayName",
                Application.class, escapeQuotes(appId));
    }

    /** In a filter, a quote inside a text is written twice. URL encoding is done by the client. */
    static String escapeQuotes(String text) {
        return text.replace("'", "''");
    }

    /** "No list" must not be mistaken for "nothing found", or we would create a duplicate app. */
    private static <T> List<T> requireList(List<T> value) {
        if (value == null) {
            throw new SetupStepException(HttpStatus.BAD_GATEWAY, "unexpected_response",
                    "Microsoft Graph answered a search without a result list.", null);
        }
        return value;
    }
}
