package com.adrian.entrascimsetup.smoketest;

import com.adrian.entrascimsetup.auth.ErrorResponse;
import com.adrian.entrascimsetup.graph.GraphDiagnosticContext;
import com.adrian.entrascimsetup.retry.GraphOperationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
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

    /** The service only throws this when there is no valid sign-in. */
    @ExceptionHandler
    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    ErrorResponse handle(GraphOperationException e) {
        GraphDiagnosticContext context = e.getLastError().getContext();
        return new ErrorResponse(context.errorCode(), context.errorMessage());
    }
}
