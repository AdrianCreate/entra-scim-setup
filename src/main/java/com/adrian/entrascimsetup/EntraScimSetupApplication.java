package com.adrian.entrascimsetup;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class EntraScimSetupApplication {

    public static void main(String[] args) {
        SpringApplication.run(EntraScimSetupApplication.class, args);
    }

}
