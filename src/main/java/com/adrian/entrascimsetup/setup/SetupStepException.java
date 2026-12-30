package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.graph.GraphApiException;
import org.springframework.http.HttpStatus;

/** A setup step that stopped for a reason the admin has to look at. Repeating it blindly won't help. */
public class SetupStepException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;

    SetupStepException(HttpStatus status, String errorCode, String message, GraphApiException cause) {
        super(message, cause);
        this.status = status;
        this.errorCode = errorCode;
    }

    HttpStatus getStatus() {
        return status;
    }

    public String getErrorCode() {
        return errorCode;
    }

    /** @return the Graph error behind this, or null */
    GraphApiException getGraphError() {
        return (GraphApiException) getCause();
    }
}
