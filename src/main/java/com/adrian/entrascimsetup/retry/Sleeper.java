package com.adrian.entrascimsetup.retry;

import java.time.Duration;

/** Waits. Replaced in tests, so they never really sleep. */
@FunctionalInterface
public interface Sleeper {

    void sleep(Duration duration) throws InterruptedException;
}
