package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.auth.ErrorResponse;
import com.adrian.entrascimsetup.auth.NotSignedInException;
import com.adrian.entrascimsetup.graph.GraphApiException;
import com.adrian.entrascimsetup.graph.GraphDiagnosticContext;
import com.adrian.entrascimsetup.graph.GraphErrorCategory;
import com.adrian.entrascimsetup.retry.GraphOperationException;
import com.adrian.entrascimsetup.retry.RetryAttemptRecord;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns failed Graph work into a JSON error with everything needed to investigate it. */
@RestControllerAdvice
class GraphErrorHandler {

    private static final Logger log = LoggerFactory.getLogger(GraphErrorHandler.class);

    /** Secrets were already masked by the Graph client. Fields without a value are left out. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record GraphErrorResponse(
            String error,
            String message,
            GraphErrorCategory category,
            GraphDiagnosticContext graph,
            String operation,
            GraphOperationException.StopReason stopReason,
            List<RetryAttemptRecord> attempts) {
    }

    @ExceptionHandler
    ResponseEntity<GraphErrorResponse> handle(GraphOperationException e) {
        GraphApiException last = e.getLastError();
        if (last == null) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new GraphErrorResponse(
                    "not_ready", e.getMessage(), null, null,
                    e.getOperationName(), e.getStopReason(), e.getAttempts()));
        }
        HttpStatus status = last.getCategory() == GraphErrorCategory.PERMANENT_AUTH
                ? HttpStatus.UNAUTHORIZED : HttpStatus.BAD_GATEWAY;
        return ResponseEntity.status(status).body(new GraphErrorResponse(
                last.getContext().errorCode(), last.getContext().errorMessage(), last.getCategory(),
                last.getContext(), e.getOperationName(), e.getStopReason(), e.getAttempts()));
    }

    @ExceptionHandler
    ResponseEntity<ErrorResponse> handle(NotSignedInException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorResponse(e.getContext().errorCode(), e.getMessage()));
    }

    @ExceptionHandler
    ResponseEntity<GraphErrorResponse> handle(SetupStepException e) {
        log.warn("Setup step stopped: {}: {}", e.getErrorCode(), e.getMessage());
        GraphApiException cause = e.getGraphError();
        return ResponseEntity.status(e.getStatus()).body(new GraphErrorResponse(
                e.getErrorCode(), e.getMessage(), cause == null ? null : cause.getCategory(),
                cause == null ? null : cause.getContext(), null, null, null));
    }
}
