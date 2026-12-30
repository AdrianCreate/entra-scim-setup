package com.adrian.entrascimsetup.setup;

import java.util.List;

/**
 * @param complete false if something that should be deleted could not be
 * @param items    everything the search found; empty if there was nothing to clean up
 */
public record CleanupSummary(boolean complete, List<Item> items) {

    public enum Outcome {
        DELETED,
        /** It had disappeared before we deleted it, e.g. together with its application. */
        ALREADY_GONE,
        /** Not ours to delete; see the detail text. */
        SKIPPED,
        FAILED
    }

    /** @param detail why it was skipped or failed, otherwise null */
    public record Item(String type, String id, String appId, String displayName, Outcome outcome, String detail) {
    }
}
