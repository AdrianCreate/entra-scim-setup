package com.adrian.entrascimsetup.setup;

import static com.adrian.entrascimsetup.setup.ResourceCreator.isPresent;

import com.adrian.entrascimsetup.config.EntraProperties;
import com.adrian.entrascimsetup.config.RetryProperties;
import com.adrian.entrascimsetup.graph.MicrosoftGraphClient;
import com.adrian.entrascimsetup.retry.GraphRetryExecutor;
import com.adrian.entrascimsetup.safety.ResourceNamingGuard;
import com.adrian.entrascimsetup.setup.EnterpriseAppDirectory.Application;
import com.adrian.entrascimsetup.setup.EnterpriseAppDirectory.ServicePrincipal;
import com.adrian.entrascimsetup.setup.ResourceCreator.Ready;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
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
    private final ResourceCreator creator;
    private final GraphRetryExecutor retry;
    private final RetryProperties policies;
    private final ResourceNamingGuard guard;
    private final EntraProperties entra;

    EnterpriseAppService(EnterpriseAppDirectory directory, MicrosoftGraphClient graph, ResourceCreator creator,
                         GraphRetryExecutor retry, RetryProperties policies, ResourceNamingGuard guard,
                         EntraProperties entra) {
        this.directory = directory;
        this.graph = graph;
        this.creator = creator;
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

    EnterpriseAppResult findOrCreate() {
        return findOrCreate(app -> { });
    }

    /**
     * Synchronized, so that clicking twice cannot create two apps.
     *
     * @param onExists told as soon as the app exists, even if it does not become usable in time
     */
    synchronized EnterpriseAppResult findOrCreate(Consumer<EnterpriseAppResult> onExists) {
        Optional<EnterpriseAppResult> existing = find();
        existing.ifPresent(onExists);
        return existing.orElseGet(() -> create(guard.prefixed(BASE_NAME), onExists));
    }

    /** For later steps, which make no sense without the app and its assigned group. */
    EnterpriseAppResult requireExisting() {
        return find().orElseThrow(() -> new SetupStepException(HttpStatus.CONFLICT, "app_missing",
                "The enterprise app does not exist yet. Run POST /api/entra/steps/group-assignment first.", null));
    }

    private Optional<EnterpriseAppResult> find() {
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
        return matches.stream().findFirst().map(this::reuse);
    }

    private EnterpriseAppResult reuse(ServicePrincipal existing) {
        Application application = retry.execute("read application", policies.standard(),
                () -> directory.getApplicationByAppId(existing.appId()));
        return toResult(application.id(), existing, false, 0);
    }

    private EnterpriseAppResult create(String name, Consumer<EnterpriseAppResult> onExists) {
        ApplicationTemplate template = retry.execute("read non-gallery template", policies.standard(),
                directory::getNonGalleryTemplate);
        if (template == null || !template.supportsProvisioning()) {
            throw new SetupStepException(HttpStatus.BAD_GATEWAY, "unsuitable_template",
                    "Microsoft's template for custom apps does not offer provisioning: " + template, null);
        }

        CreatedApp created = creator.create("app", name, () -> graph.post("/applicationTemplates/{id}/instantiate",
                Map.of("displayName", name), CreatedApp.class, template.id()));
        if (created == null || !created.hasIds()) {
            throw new SetupStepException(HttpStatus.BAD_GATEWAY, "unexpected_response",
                    "Graph accepted the new app '" + name + "' but did not return its IDs. Run this step again.", null);
        }
        String servicePrincipalId = created.servicePrincipal().id();
        log.info("Created app '{}': application={}, servicePrincipal={}",
                name, created.application().id(), servicePrincipalId);
        onExists.accept(new EnterpriseAppResult(created.application().id(), servicePrincipalId,
                created.servicePrincipal().appId(), name, true, 0, List.of()));

        Ready<ServicePrincipal> ready = creator.waitUntilUsable("app",
                () -> directory.getServicePrincipal(servicePrincipalId),
                app -> isPresent(app.id()) && isPresent(app.appId()) && isPresent(app.displayName()),
                () -> directory.findServicePrincipals(name),
                app -> servicePrincipalId.equals(app.id()));
        return toResult(created.application().id(), ready.value(), true, ready.attempts());
    }

    private static EnterpriseAppResult toResult(String applicationObjectId, ServicePrincipal app,
                                                boolean created, int readinessAttempts) {
        return new EnterpriseAppResult(applicationObjectId, app.id(), app.appId(), app.displayName(), created,
                readinessAttempts, app.appRoles() == null ? List.of() : app.appRoles());
    }
}
