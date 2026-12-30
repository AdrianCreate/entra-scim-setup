package com.adrian.entrascimsetup.setup;

enum SetupStepStatus {
    PENDING,
    RUNNING,
    SUCCEEDED,
    FAILED,
    /** Not tried, because an earlier step failed. */
    SKIPPED
}
