package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.auth.SessionTokenStore;
import com.adrian.entrascimsetup.config.ScimProperties;
import com.adrian.entrascimsetup.retry.GraphOperationException;
import com.adrian.entrascimsetup.scim.ScimTokenService;
import com.adrian.entrascimsetup.setup.SetupStepRecord.Outcome;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Runs all setup steps in the background, one after the other, and records what happened.
 *
 * <p>There is no separate "resume": every step finds and reuses what exists, so starting again continues
 * where the last run stopped. Runs are kept in memory only.
 */
@Service
class ScimSetupOrchestrator {

    static final int MAX_RUNS = 20;

    private static final Logger log = LoggerFactory.getLogger(ScimSetupOrchestrator.class);

    private final SessionTokenStore signIns;
    private final EnterpriseAppService apps;
    private final GroupAndAssignmentService groups;
    private final ProvisioningJobService provisioning;
    private final TenantCleanupService cleanup;
    private final ScimTokenService scimTokens;
    private final ScimProperties scim;
    private final ManualFallbackWriter fallback;
    private final Executor executor;
    private final Clock clock;

    private final Map<String, SetupRunState> runs = new ConcurrentHashMap<>();
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile String latestRunId;

    ScimSetupOrchestrator(SessionTokenStore signIns, EnterpriseAppService apps, GroupAndAssignmentService groups,
                          ProvisioningJobService provisioning, TenantCleanupService cleanup,
                          ScimTokenService scimTokens, ScimProperties scim, ManualFallbackWriter fallback,
                          Executor setupExecutor, Clock clock) {
        this.signIns = signIns;
        this.apps = apps;
        this.groups = groups;
        this.provisioning = provisioning;
        this.cleanup = cleanup;
        this.scimTokens = scimTokens;
        this.scim = scim;
        this.fallback = fallback;
        this.executor = setupExecutor;
        this.clock = clock;
    }

    /** Thrown after a failed step was recorded, only to skip the steps after it. */
    private static class RunStopped extends RuntimeException {
    }

    /** Returns at once; the work continues in the background. */
    SetupStartResponse startRun() {
        Executor asThisAdmin = signIns.carryTo(executor); // stops here if nobody is signed in
        // Before the new token: a second click must not end the token that the current run is using.
        claim();
        String previousRunId = latestRunId;
        SetupRunState run = SetupRunState.starting(UUID.randomUUID().toString(), clock.instant());
        try {
            String scimToken = scimTokens.generateAndActivate().token();
            remember(run);
            asThisAdmin.execute(() -> perform(run.runId(), scimToken));
            return new SetupStartResponse(run.runId(), run, scimToken, SetupStartResponse.TOKEN_WARNING);
        } catch (RuntimeException e) { // never started, e.g. because the app is shutting down
            runs.remove(run.runId());
            latestRunId = previousRunId;
            busy.set(false);
            throw e;
        }
    }

    SetupRunState getRun(String runId) {
        return Optional.ofNullable(runs.get(runId)).orElseThrow(() -> new SetupStepException(HttpStatus.NOT_FOUND,
                "unknown_run", "There is no setup run with this ID. Runs are forgotten when the app restarts.", null));
    }

    /** @return the idle state if no setup has run yet */
    SetupRunState getLatest() {
        String id = latestRunId;
        SetupRunState latest = id == null ? null : runs.get(id);
        return latest == null ? SetupRunState.idle() : latest;
    }

    /** Works without any earlier run, too. Refused during a run, because it would end the token in use. */
    FallbackTokenResponse generateManualFallbackToken() {
        return whileIdle(() -> {
            String token = scimTokens.generateAndActivate().token();
            SetupRunState latest = getLatest();
            ManualFallbackGuide guide = fallback.write(latest);
            if (latest.runId() != null) {
                update(latest.runId(), run -> run.withManualFallback(guide)); // it names the new token
            }
            return new FallbackTokenResponse(scim.endpointUrl(), token, FallbackTokenResponse.TOKEN_WARNING, guide);
        });
    }

    /** Refused during a run, which would lose its objects. Afterwards the latest run says nothing useful any more. */
    CleanupSummary cleanUp() {
        return whileIdle(() -> {
            latestRunId = null;
            return cleanup.cleanUp();
        });
    }

    // ---- the run itself ----

    /** @param scimToken passed on to the last step only; never stored or logged */
    private void perform(String runId, String scimToken) {
        log.info("Setup run {} started", runId);
        try {
            step(runId, SetupStepName.PREFLIGHT_CHECK, () -> {
                checkPreconditions(scimToken);
                return scim.endpointUrl();
            }, address -> new Outcome(null, null, "Signed in, and Entra will use " + address, null));

            EnterpriseAppResult app = step(runId, SetupStepName.ENSURE_ENTERPRISE_APP,
                    () -> apps.findOrCreate(found -> updateResources(runId, r -> r.withApp(found))),
                    ScimSetupOrchestrator::describe);

            step(runId, SetupStepName.ENSURE_GROUP_AND_ASSIGNMENT, () -> {
                GroupAssignmentResult result = groups.ensureGroupIsAssigned(app,
                        found -> updateResources(runId, r -> r.withGroup(found)));
                updateResources(runId, r -> r.withAssignedRole(result.selectedRole().displayName()));
                return result;
            }, ScimSetupOrchestrator::describe);

            step(runId, SetupStepName.CONFIGURE_PROVISIONING_JOB, () -> {
                ProvisioningJobResult result = provisioning.setUp(app, scimToken,
                        (jobId, running) -> updateResources(runId, r -> r.withJob(jobId, running)));
                updateResources(runId, r -> r.withJob(result.jobId(), true));
                return result;
            }, ScimSetupOrchestrator::describe);

            update(runId, run -> run.succeeded(clock.instant()));
            log.info("Setup run {} succeeded", runId);
        } catch (RunStopped e) {
            log.info("Setup run {} stopped", runId);
        } finally {
            busy.set(false);
        }
    }

    private <T> T step(String runId, SetupStepName name, Supplier<T> action, Function<T, Outcome> describe) {
        update(runId, run -> run.stepRunning(name, clock.instant()));
        try {
            T result = action.get();
            Outcome outcome = describe.apply(result);
            update(runId, run -> run.stepSucceeded(name, outcome, clock.instant()));
            log.info("Setup run {}: {} succeeded. {}", runId, name, outcome.summary());
            return result;
        } catch (RuntimeException | Error e) { // everything, or the run would look busy forever
            recordFailure(runId, name, e);
            throw new RunStopped();
        }
    }

    private void recordFailure(String runId, SetupStepName name, Throwable error) {
        StepDiagnostic diagnostic = StepDiagnostic.of(error);
        Integer attempts = error instanceof GraphOperationException e ? e.getAttempts().size() : null;
        log.warn("Setup run {}: {} failed: {}", runId, name, diagnostic);
        if ("unexpected_error".equals(diagnostic.errorCode())) {
            log.error("Unexpected error in setup run {}", runId, error);
        }
        Instant now = clock.instant();
        update(runId, run -> {
            SetupRunState failed = run.failed(name, diagnostic, attempts, now);
            return failed.withManualFallback(fallback.write(failed));
        });
    }

    private void checkPreconditions(String scimToken) {
        signIns.getAccessToken(); // throws if the sign-in has expired
        provisioning.requirePublicAddress();
        if (!scimTokens.isValid(scimToken)) {
            throw new SetupStepException(HttpStatus.CONFLICT, "scim_token_replaced",
                    "A newer SCIM token was created after this setup started. Run the setup again.", null);
        }
    }

    private static Outcome describe(EnterpriseAppResult app) {
        return new Outcome(!app.created(), app.created() ? app.readinessAttempts() : null,
                "%s '%s', which has %d roles".formatted(app.created() ? "Created" : "Reused", app.displayName(),
                        app.appRoles().size()), null);
    }

    private static Outcome describe(GroupAssignmentResult group) {
        return new Outcome(!group.groupCreated(), group.groupCreated() ? group.groupReadinessAttempts() : null,
                "%s '%s'; %s with the role '%s'".formatted(group.groupCreated() ? "Created" : "Reused",
                        group.groupDisplayName(), group.assignmentCreated() ? "assigned it" : "it was already assigned",
                        group.selectedRole().displayName()), group.warning());
    }

    private static Outcome describe(ProvisioningJobResult job) {
        return new Outcome(!job.jobCreated(), job.jobCreated() ? job.jobReadinessAttempts() : null,
                "%s the provisioning job; Entra reached our SCIM receiver; %s".formatted(
                        job.jobCreated() ? "Created" : "Reused",
                        job.alreadyRunning() ? "the job was already running" : "the job was started"), null);
    }

    // ---- bookkeeping ----

    /** Runs a single action alone: refused while anything else is changing the tenant or the token. */
    <T> T whileIdle(Supplier<T> action) {
        claim();
        try {
            return action.get();
        } finally {
            busy.set(false);
        }
    }

    private void claim() {
        if (!busy.compareAndSet(false, true)) {
            throw new SetupStepException(HttpStatus.CONFLICT, "setup_in_progress",
                    "The setup, a single step or a cleanup is still running. Wait until it has finished.", null);
        }
    }

    /** Only called while {@link #busy}, so two runs cannot be added at once. */
    private void remember(SetupRunState run) {
        if (runs.size() >= MAX_RUNS) {
            runs.values().stream().min(Comparator.comparing(SetupRunState::startedAt))
                    .ifPresent(oldest -> runs.remove(oldest.runId()));
        }
        runs.put(run.runId(), run);
        latestRunId = run.runId();
    }

    private void update(String runId, UnaryOperator<SetupRunState> change) {
        runs.computeIfPresent(runId, (id, run) -> change.apply(run));
    }

    private void updateResources(String runId, UnaryOperator<TenantResourceSnapshot> change) {
        update(runId, run -> run.withResources(change));
    }
}
