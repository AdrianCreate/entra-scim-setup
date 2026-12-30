package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.setup.SetupStepRecord.Outcome;
import java.time.Instant;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Everything the admin may see about one setup run. It never contains the SCIM token or the sign-in.
 * Never changed: each transition creates a new state, so a reader never sees a half-finished one.
 *
 * @param runId          null if no setup has run yet
 * @param overallStatus  null if no setup has run yet
 * @param canResume      true if starting again continues this run's work
 * @param manualFallback null unless the run failed or a fallback token was requested
 */
record SetupRunState(
        String runId,
        SetupOverallStatus overallStatus,
        Instant startedAt,
        Instant finishedAt,
        boolean canResume,
        List<SetupStepRecord> steps,
        TenantResourceSnapshot resources,
        ManualFallbackGuide manualFallback) {

    /** For "no setup has run yet". */
    static SetupRunState idle() {
        return new SetupRunState(null, null, null, null, false,
                Stream.of(SetupStepName.values()).map(SetupStepRecord::pending).toList(),
                TenantResourceSnapshot.EMPTY, null);
    }

    static SetupRunState starting(String runId, Instant now) {
        SetupRunState idle = idle();
        return new SetupRunState(runId, SetupOverallStatus.RUNNING, now, null, false, idle.steps(), idle.resources(),
                null);
    }

    SetupRunState stepRunning(SetupStepName name, Instant now) {
        return withStep(name, step -> step.running(now));
    }

    SetupRunState stepSucceeded(SetupStepName name, Outcome outcome, Instant now) {
        return withStep(name, step -> step.succeeded(outcome, now));
    }

    /** Ends the run: the steps after the failed one are skipped. */
    SetupRunState failed(SetupStepName name, StepDiagnostic diagnostic, Integer attempts, Instant now) {
        List<SetupStepRecord> ended = withStep(name, step -> step.failed(diagnostic, attempts, now)).steps().stream()
                .map(step -> step.status() == SetupStepStatus.PENDING ? step.skipped() : step)
                .toList();
        SetupOverallStatus status = resources.servicePrincipalId() == null
                ? SetupOverallStatus.FAILED : SetupOverallStatus.PARTIAL_FAILURE;
        return new SetupRunState(runId, status, startedAt, now, true, ended, resources, manualFallback);
    }

    SetupRunState succeeded(Instant now) {
        return new SetupRunState(runId, SetupOverallStatus.SUCCEEDED, startedAt, now, false, steps, resources,
                manualFallback);
    }

    SetupRunState withResources(UnaryOperator<TenantResourceSnapshot> change) {
        return new SetupRunState(runId, overallStatus, startedAt, finishedAt, canResume, steps,
                change.apply(resources), manualFallback);
    }

    SetupRunState withManualFallback(ManualFallbackGuide guide) {
        return new SetupRunState(runId, overallStatus, startedAt, finishedAt, canResume, steps, resources, guide);
    }

    boolean hasSucceeded(SetupStepName name) {
        return steps.stream().anyMatch(step -> step.step() == name && step.status() == SetupStepStatus.SUCCEEDED);
    }

    private SetupRunState withStep(SetupStepName name, UnaryOperator<SetupStepRecord> change) {
        List<SetupStepRecord> changed = steps.stream()
                .map(step -> step.step() == name ? change.apply(step) : step)
                .toList();
        return new SetupRunState(runId, overallStatus, startedAt, finishedAt, canResume, changed, resources,
                manualFallback);
    }
}
