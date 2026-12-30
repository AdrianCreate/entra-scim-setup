package com.adrian.entrascimsetup.setup;

import static com.adrian.entrascimsetup.setup.ResourceCreator.isPresent;

import com.adrian.entrascimsetup.config.RetryProperties;
import com.adrian.entrascimsetup.config.ScimProperties;
import com.adrian.entrascimsetup.graph.GraphErrorCategory;
import com.adrian.entrascimsetup.graph.MicrosoftGraphClient;
import com.adrian.entrascimsetup.retry.GraphOperationException;
import com.adrian.entrascimsetup.retry.GraphRetryExecutor;
import com.adrian.entrascimsetup.safety.ResourceNamingGuard;
import com.adrian.entrascimsetup.setup.ProvisioningSchema.Prepared;
import com.adrian.entrascimsetup.setup.ResourceCreator.Ready;
import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Sets up the job with which Entra regularly sends the assigned users to our SCIM receiver. */
@Service
class ProvisioningJobService {

    /** Microsoft's name for the generic SCIM job; seen in the app's template list (docs/recon-notes.md). */
    private static final String TEMPLATE_ID = "scim";
    private static final String JOBS = "/servicePrincipals/{id}/synchronization/jobs";
    private static final String JOB = JOBS + "/{jobId}";

    private static final Logger log = LoggerFactory.getLogger(ProvisioningJobService.class);

    private final MicrosoftGraphClient graph;
    private final ResourceCreator creator;
    private final GraphRetryExecutor retry;
    private final RetryProperties policies;
    private final ResourceNamingGuard guard;
    private final ScimProperties scim;
    private final JsonMapper jsonMapper;

    ProvisioningJobService(MicrosoftGraphClient graph, ResourceCreator creator, GraphRetryExecutor retry,
                           RetryProperties policies, ResourceNamingGuard guard, ScimProperties scim,
                           JsonMapper jsonMapper) {
        this.graph = graph;
        this.creator = creator;
        this.retry = retry;
        this.policies = policies;
        this.guard = guard;
        this.scim = scim;
        this.jsonMapper = jsonMapper;
    }

    private record Job(String id, String templateId, Schedule schedule, Status status) {

        /** In quarantine, Entra has nearly given up on us although the schedule still says "Active". */
        boolean isRunningNormally() {
            return schedule != null && "Active".equalsIgnoreCase(schedule.state())
                    && (status == null || !"Quarantine".equalsIgnoreCase(status.code()));
        }
    }

    private record Schedule(String state) {
    }

    private record Status(String code) {
    }

    private record Jobs(List<Job> value) {
    }

    /** Told that a job exists, and whether it is running normally. */
    @FunctionalInterface
    interface JobListener {
        void jobExists(String jobId, boolean running);
    }

    ProvisioningJobResult setUp(EnterpriseAppResult app, String secretToken) {
        return setUp(app, secretToken, (jobId, running) -> { });
    }

    /**
     * Safe to run again: it reuses the job, and saves the address and token anew.
     *
     * @param secretToken the active SCIM token. It is passed on to Entra and never logged or returned.
     * @param listener    told as soon as the job exists, even if it cannot be started afterwards
     */
    synchronized ProvisioningJobResult setUp(EnterpriseAppResult app, String secretToken, JobListener listener) {
        requirePublicAddress();
        guard.requireAllowed(app.displayName());
        String spId = app.servicePrincipalId();

        Optional<Job> existing = findJob(spId);
        existing.ifPresent(found -> listener.jobExists(found.id(), found.isRunningNormally()));
        Ready<Job> job = existing.map(found -> new Ready<>(found, 0)).orElseGet(() -> createJob(app, listener));
        String jobId = job.value().id();

        testConnection(spId, jobId, secretToken);
        saveCredentials(spId, secretToken);
        Prepared schema = sendOnlyUsers(spId, jobId);

        boolean alreadyRunning = job.value().isRunningNormally();
        if (!alreadyRunning) {
            onNewObject("start provisioning job", () -> graph.post(JOB + "/start", null, Void.class, spId, jobId));
            log.info("Started provisioning job {}", jobId);
        }
        return new ProvisioningJobResult(spId, jobId, existing.isEmpty(), job.attempts(), true, schema.userRuleId(),
                schema.groupSyncDisabled(), schema.mappedUserAttributes(), !alreadyRunning, alreadyRunning);
    }

    /** Provisions one user now instead of waiting for the next regular run. Changes nothing in the setup. */
    OnDemandResult provisionUserOnDemand(EnterpriseAppResult app, String userObjectId) {
        guard.requireAllowed(app.displayName());
        String spId = app.servicePrincipalId();
        Job job = findJob(spId).orElseThrow(() -> new SetupStepException(HttpStatus.CONFLICT, "job_missing",
                "There is no provisioning job yet. Run POST /api/entra/steps/provisioning-job first.", null));
        String userRuleId = ProvisioningSchema.sendOnlyUsers(readSchema(spId, job.id())).userRuleId();
        return provisionUserOnDemand(spId, job.id(), userRuleId, userObjectId);
    }

    /** Entra itself checks that the user is assigned to the app, and answers "Skipped" if not. */
    OnDemandResult provisionUserOnDemand(String spId, String jobId, String userRuleId, String userObjectId) {
        Map<String, Object> body = Map.of("parameters", List.of(Map.of(
                "ruleId", userRuleId,
                "subjects", List.of(Map.of("objectId", userObjectId, "objectTypeName", "User")))));
        JsonNode answer = retry.execute("provision user on demand", policies.standard(),
                () -> graph.post(JOB + "/provisionOnDemand", body, JsonNode.class, spId, jobId));
        OnDemandResult result = OnDemandResult.parse(jsonMapper, answer);
        log.info("On-demand provisioning of user {}: {} {} {}", userObjectId, result.status(), result.errorCode(),
                result.description());
        return result;
    }

    /** Microsoft calls this address from the internet, so one that only works on this computer is useless. */
    void requirePublicAddress() {
        if (!isPublicHttps(scim.publicBaseUrl())) {
            throw new SetupStepException(HttpStatus.CONFLICT, "invalid_public_url",
                    "SCIM_PUBLIC_BASE_URL must be a public https address, such as the one of your tunnel. It is: "
                            + scim.publicBaseUrl(), null);
        }
    }

    static boolean isPublicHttps(String url) {
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url.strip());
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            return false;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        try {
            InetAddress ip = InetAddress.ofLiteral(host.replaceAll("[\\[\\]]", ""));
            return !(ip.isLoopbackAddress() || ip.isAnyLocalAddress() || ip.isSiteLocalAddress()
                    || ip.isLinkLocalAddress());
        } catch (IllegalArgumentException e) { // a name, not an IP address
            return host.contains(".") && !host.endsWith(".localhost") && !host.endsWith(".local");
        }
    }

    // ---- job ----

    private Optional<Job> findJob(String spId) {
        List<Job> jobs = onNewObject("find provisioning job", () -> listJobs(spId));
        if (jobs.size() > 1) {
            throw new SetupStepException(HttpStatus.CONFLICT, "duplicate_jobs",
                    "Found %d SCIM provisioning jobs, so it is unclear which one to use. Job IDs: %s"
                            .formatted(jobs.size(), jobs.stream().map(Job::id).toList()), null);
        }
        return jobs.stream().findFirst();
    }

    private List<Job> listJobs(String spId) {
        Jobs page = graph.get(JOBS, Jobs.class, spId);
        return EnterpriseAppDirectory.requireList(page == null ? null : page.value()).stream()
                .filter(job -> TEMPLATE_ID.equalsIgnoreCase(job.templateId()))
                .toList();
    }

    private Ready<Job> createJob(EnterpriseAppResult app, JobListener listener) {
        String spId = app.servicePrincipalId();
        Job created = creator.createInNewObject("provisioning job", app.displayName(),
                () -> graph.post(JOBS, Map.of("templateId", TEMPLATE_ID), Job.class, spId));
        if (created == null || !isPresent(created.id())) {
            throw new SetupStepException(HttpStatus.BAD_GATEWAY, "unexpected_response",
                    "Graph accepted the new provisioning job but did not return its ID. Run this step again.", null);
        }
        log.info("Created provisioning job {}", created.id());
        listener.jobExists(created.id(), false);
        return creator.waitUntilUsable("provisioning job",
                () -> graph.get(JOB, Job.class, spId, created.id()),
                job -> isPresent(job.id()),
                () -> listJobs(spId),
                job -> created.id().equals(job.id()));
    }

    // ---- address and token ----

    private void saveCredentials(String spId, String secretToken) {
        Map<String, Object> body = Map.of("value", List.of(
                secret("BaseAddress", scim.endpointUrl()),
                secret("SecretToken", secretToken),
                // Only users assigned to the app. In the shared tenant, "true" would send us everybody.
                secret("SyncAll", "false")));
        onNewObject("save SCIM address and token", () -> {
            graph.put("/servicePrincipals/{id}/synchronization/secrets", body, spId);
            return null;
        });
        log.info("Saved the SCIM address {} and a token in Entra", scim.endpointUrl());
    }

    /**
     * Entra calls our SCIM receiver while this request is running. The address and token are sent along:
     * testing the saved ones right after saving failed with "CredentialsMissing" (docs/ai-mistakes-log.md).
     */
    private void testConnection(String spId, String jobId, String secretToken) {
        Map<String, Object> body = Map.of("credentials", List.of(
                secret("BaseAddress", scim.endpointUrl()),
                secret("SecretToken", secretToken)));
        try {
            onNewObject("test SCIM connection",
                    () -> graph.post(JOB + "/validateCredentials", body, Void.class, spId, jobId));
        } catch (GraphOperationException e) {
            GraphErrorCategory category = e.getLastError().getCategory();
            if (category != GraphErrorCategory.PERMANENT_LICENSE_OR_INPUT
                    && category != GraphErrorCategory.PERMANENT_OTHER) {
                throw e; // about our access to Graph, not about the SCIM receiver
            }
            throw new SetupStepException(HttpStatus.BAD_GATEWAY, "scim_connection_failed",
                    "Entra's connection test for " + scim.endpointUrl() + " failed, so nothing was saved or started. "
                            + "Usual causes: the tunnel is not running, SCIM_PUBLIC_BASE_URL is not its current "
                            + "address, or a newer SCIM token was created meanwhile. Microsoft's answer: "
                            + e.getLastError().getContext().errorMessage(), e.getLastError());
        }
    }

    private static Map<String, String> secret(String key, String value) {
        return Map.of("key", key, "value", value);
    }

    // ---- schema ----

    private Prepared sendOnlyUsers(String spId, String jobId) {
        JsonNode schema = readSchema(spId, jobId);
        Prepared prepared = ProvisioningSchema.sendOnlyUsers(schema);
        if (prepared.isChanged()) {
            onNewObject("update provisioning schema", () -> {
                graph.put(JOB + "/schema", schema, spId, jobId);
                return null;
            });
            log.info("Updated provisioning schema: user sync switched on={}, group sync switched off={}",
                    prepared.userSyncEnabled(), prepared.groupSyncDisabled());
        }
        return prepared;
    }

    private JsonNode readSchema(String spId, String jobId) {
        JsonNode schema = onNewObject("read provisioning schema",
                () -> graph.get(JOB + "/schema", JsonNode.class, spId, jobId));
        if (schema == null) {
            throw new SetupStepException(HttpStatus.BAD_GATEWAY, "unexpected_response",
                    "Graph returned an empty provisioning schema.", null);
        }
        return schema;
    }

    /** App and job may both be seconds old, so "not found" is worth another try. All uses are safe to repeat. */
    private <T> T onNewObject(String operation, Supplier<T> action) {
        return retry.executeAfterCreate(operation, policies.postCreate(), action);
    }
}
