package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.config.EntraProperties;
import com.adrian.entrascimsetup.config.RetryProperties;
import com.adrian.entrascimsetup.graph.GraphApiException;
import com.adrian.entrascimsetup.graph.GraphErrorCategory;
import com.adrian.entrascimsetup.graph.MicrosoftGraphClient;
import com.adrian.entrascimsetup.retry.GraphRetryExecutor;
import com.adrian.entrascimsetup.safety.ResourceNamingGuard;
import com.adrian.entrascimsetup.setup.EnterpriseAppDirectory.Application;
import com.adrian.entrascimsetup.setup.EnterpriseAppDirectory.ServicePrincipal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Finds our SCIM enterprise app, or creates it and waits until it is usable. */
@Service
class EnterpriseAppService {

    /** Becomes "adrian-scim-app" with the default prefix. */
    static final String BASE_NAME = "scim-app";

    private static final Logger log = LoggerFactory.getLogger(EnterpriseAppService.class);

    private final EnterpriseAppDirectory directory;
    private final MicrosoftGraphClient graph;
    private final GraphRetryExecutor retry;
    private final RetryProperties policies;
    private final ResourceNamingGuard guard;
    private final EntraProperties entra;

    EnterpriseAppService(EnterpriseAppDirectory directory, MicrosoftGraphClient graph, GraphRetryExecutor retry,
                         RetryProperties policies, ResourceNamingGuard guard, EntraProperties entra) {
        this.directory = directory;
        this.graph = graph;
        this.retry = retry;
        this.policies = policies;
        this.guard = guard;
        this.entra = entra;
    }

    /** What Graph returns after creating an app. */
    private record CreatedApp(Application application, ServicePrincipal servicePrincipal) {

        boolean hasIds() {
            return application != null && isPresent(application.id())
                    && servicePrincipal != null && isPresent(servicePrincipal.id());
        }
    }

    /** Synchronized, so that clicking twice cannot create two apps. */
    synchronized EnterpriseAppResult findOrCreate() {
        String name = guard.prefixed(BASE_NAME);
        List<ServicePrincipal> matches = retry.execute("find app by name", policies.standard(),
                        () -> directory.findServicePrincipals(name)).stream()
                .filter(found -> name.equals(found.displayName()))
                .filter(found -> !entra.clientId().equalsIgnoreCase(found.appId())) // our own sign-in app
                .toList();
        if (matches.size() > 1) {
            throw new SetupStepException(HttpStatus.CONFLICT, "duplicate_apps",
                    "Found %d enterprise apps named '%s', so it is unclear which one to use. Service principal IDs: %s"
                            .formatted(matches.size(), name, matches.stream().map(ServicePrincipal::id).toList()), null);
        }
        return matches.isEmpty() ? create(name) : reuse(matches.getFirst());
    }

    private EnterpriseAppResult reuse(ServicePrincipal existing) {
        Application application = retry.execute("read application", policies.standard(),
                () -> directory.getApplicationByAppId(existing.appId()));
        return toResult(application.id(), existing, false, 0);
    }

    private EnterpriseAppResult create(String name) {
        ApplicationTemplate template = retry.execute("read non-gallery template", policies.standard(),
                directory::getNonGalleryTemplate);
        if (template == null || !template.supportsProvisioning()) {
            throw new SetupStepException(HttpStatus.BAD_GATEWAY, "unsuitable_template",
                    "Microsoft's template for custom apps does not offer provisioning: " + template, null);
        }

        CreatedApp created = retry.execute("create app", policies.standard(), () -> instantiate(template.id(), name));
        if (created == null || !created.hasIds()) {
            throw new SetupStepException(HttpStatus.BAD_GATEWAY, "unexpected_response",
                    "Graph accepted the new app '" + name + "' but did not return its IDs. Run this step again.", null);
        }
        String servicePrincipalId = created.servicePrincipal().id();
        log.info("Created app '{}': application={}, servicePrincipal={}",
                name, created.application().id(), servicePrincipalId);

        AtomicInteger attempts = new AtomicInteger();
        ServicePrincipal ready = retry.waitUntilReady("wait for new app", policies.postCreate(), () -> {
            attempts.incrementAndGet();
            return directory.getServicePrincipal(servicePrincipalId);
        }, found -> isPresent(found.id()) && isPresent(found.appId()) && isPresent(found.displayName()));

        // Being readable by ID does not mean the search knows it yet, and the next run depends on the search.
        retry.waitUntilReady("wait until new app can be found by name", policies.postCreate(),
                () -> directory.findServicePrincipals(name),
                found -> found.stream().anyMatch(app -> servicePrincipalId.equals(app.id())));

        return toResult(created.application().id(), ready, true, attempts.get());
    }

    /**
     * Creating is only repeated if Graph clearly did not do it (e.g. 429). After a timeout or server
     * error the app may exist without being visible yet, so repeating could create a second one.
     */
    private CreatedApp instantiate(String templateId, String name) {
        guard.requireAllowed(name);
        try {
            return graph.post("/applicationTemplates/{id}/instantiate", Map.of("displayName", name),
                    CreatedApp.class, templateId);
        } catch (GraphApiException e) {
            Integer status = e.getContext().httpStatus();
            if (e.getCategory() == GraphErrorCategory.TRANSIENT_INFRA && (status == null || status >= 500)) {
                throw new SetupStepException(HttpStatus.BAD_GATEWAY, "create_outcome_unknown",
                        "It is unclear whether '" + name + "' was created. Wait a minute, then run this step again: "
                                + "it will use the app if it exists.", e);
            }
            throw e;
        }
    }

    private static EnterpriseAppResult toResult(String applicationObjectId, ServicePrincipal app,
                                                boolean created, int readinessAttempts) {
        return new EnterpriseAppResult(applicationObjectId, app.id(), app.appId(), app.displayName(), created,
                readinessAttempts, app.appRoles() == null ? List.of() : app.appRoles());
    }

    private static boolean isPresent(String value) {
        return value != null && !value.isBlank();
    }
}
