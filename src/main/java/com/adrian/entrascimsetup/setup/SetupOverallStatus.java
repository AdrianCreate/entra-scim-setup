package com.adrian.entrascimsetup.setup;

enum SetupOverallStatus {
    RUNNING,
    /** Entra reached our receiver and the job was started. Not yet a proof that a user has arrived. */
    SUCCEEDED,
    /** Stopped, but at least the app exists in the tenant. */
    PARTIAL_FAILURE,
    /** Stopped before anything was confirmed to exist in the tenant. */
    FAILED
}
