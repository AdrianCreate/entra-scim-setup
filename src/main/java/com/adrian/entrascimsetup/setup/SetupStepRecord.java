package com.adrian.entrascimsetup.setup;

import java.time.Instant;

/**
 * One step of a run. Never changed: each transition creates a new record.
 *
 * @param reused     true if the app, group or job already existed; null if that does not apply
 * @param attempts   how often we had to ask before a new object was readable, or how often the failed
 *                   operation was tried; null if neither applies
 * @param warning    something the admin should know although the step worked, otherwise null
 * @param diagnostic why the step failed, otherwise null
 */
record SetupStepRecord(
        SetupStepName step,
        String label,
        SetupStepStatus status,
        Boolean reused,
        Integer attempts,
        Instant startedAt,
        Instant finishedAt,
        String summary,
        String warning,
        StepDiagnostic diagnostic) {

    /** What a successful step has to report. */
    record Outcome(Boolean reused, Integer attempts, String summary, String warning) {
    }

    static SetupStepRecord pending(SetupStepName step) {
        return new SetupStepRecord(step, step.label(), SetupStepStatus.PENDING, null, null, null, null, null,
                null, null);
    }

    SetupStepRecord running(Instant now) {
        return new SetupStepRecord(step, label, SetupStepStatus.RUNNING, null, null, now, null, null, null, null);
    }

    SetupStepRecord succeeded(Outcome outcome, Instant now) {
        return new SetupStepRecord(step, label, SetupStepStatus.SUCCEEDED, outcome.reused(), outcome.attempts(),
                startedAt, now, outcome.summary(), outcome.warning(), null);
    }

    SetupStepRecord failed(StepDiagnostic diagnostic, Integer attempts, Instant now) {
        return new SetupStepRecord(step, label, SetupStepStatus.FAILED, null, attempts, startedAt, now, null, null,
                diagnostic);
    }

    SetupStepRecord skipped() {
        return new SetupStepRecord(step, label, SetupStepStatus.SKIPPED, null, null, null, null, null, null, null);
    }
}
