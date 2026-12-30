package com.adrian.entrascimsetup.smoketest;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SmokeTestController {

    private final SmokeTestService service;

    SmokeTestController(SmokeTestService service) {
        this.service = service;
    }

    @GetMapping("/api/entra/smoke-test")
    SmokeTestReport smokeTest() {
        return service.run();
    }
}
