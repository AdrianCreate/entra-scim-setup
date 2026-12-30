package com.adrian.entrascimsetup.setup;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class SetupExecutorConfiguration {

    /** One background thread is enough, because only one setup may run at a time. Stopping the app interrupts it. */
    @Bean(destroyMethod = "shutdownNow")
    ExecutorService setupExecutor() {
        return Executors.newSingleThreadExecutor(
                Thread.ofPlatform().daemon().name("scim-setup").factory());
    }
}
