package com.adrian.entrascimsetup.retry;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class RetryConfiguration {

    @Bean
    Sleeper sleeper() {
        return Thread::sleep;
    }

    /** Random numbers from 0 (inclusive) to 1 (exclusive). */
    @Bean
    DoubleSupplier jitterSource() {
        return () -> ThreadLocalRandom.current().nextDouble();
    }
}
