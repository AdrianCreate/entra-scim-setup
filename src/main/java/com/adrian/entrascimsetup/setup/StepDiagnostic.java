package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.graph.GraphApiException;
import com.adrian.entrascimsetup.graph.GraphDiagnosticContext;
import com.adrian.entrascimsetup.graph.GraphErrorCategory;
import com.adrian.entrascimsetup.retry.GraphOperationException;

/**
 * Why a step failed. Secrets were already masked by the Graph client. Everything about Graph is null if
 * no Graph call was involved.
 *
 * @param errorCode      our own code, such as "scim_connection_failed"; null if Graph's says it all
 * @param graphErrorCode Microsoft's code
 * @param operation      which of the step's Graph operations failed, if known
 * @param retryable      true if simply running the setup again may help, without changing anything first
 */
record StepDiagnostic(
        GraphErrorCategory category,
        Integer httpStatus,
        String errorCode,
        String graphErrorCode,
        String message,
        String operation,
        String requestId,
        String clientRequestId,
        boolean retryable) {

    static StepDiagnostic of(Throwable error) {
        return switch (error) {
            case GraphOperationException e when e.getLastError() == null ->
                    new StepDiagnostic(null, null, "not_ready", null, e.getMessage(),
                            e.getOperationName(), null, null, true);
            case GraphOperationException e
                    when e.getLastError().getCategory() == GraphErrorCategory.TRANSIENT_PROPAGATION ->
                    ofGraph(e.getLastError(), null, messageOf(e.getLastError()) + " (Often, a new object is just not "
                            + "visible everywhere in Entra yet. Wait a minute, then run the setup again.)",
                            e.getOperationName());
            case GraphOperationException e -> ofGraph(e.getLastError(), null, null, e.getOperationName());
            case SetupStepException e when e.getGraphError() != null ->
                    ofGraph(e.getGraphError(), e.getErrorCode(), e.getMessage(), null);
            case SetupStepException e ->
                    new StepDiagnostic(null, null, e.getErrorCode(), null, e.getMessage(), null, null, null, false);
            case GraphApiException e -> ofGraph(e, null, null, null);
            // Its text was not written for the admin and could contain anything, so only the type is shown.
            default -> new StepDiagnostic(null, null, "unexpected_error", null,
                    "Unexpected " + error.getClass().getSimpleName() + ". The app's log has the details.",
                    null, null, null, false);
        };
    }

    private static StepDiagnostic ofGraph(GraphApiException error, String errorCode, String message, String operation) {
        GraphDiagnosticContext graph = error.getContext();
        return new StepDiagnostic(error.getCategory(), graph.httpStatus(), errorCode, graph.errorCode(),
                message == null ? messageOf(error) : message, operation, graph.requestId(), graph.clientRequestId(),
                error.isRetryable(true));
    }

    private static String messageOf(GraphApiException error) {
        String message = error.getContext().errorMessage();
        return message == null ? error.getMessage() : message;
    }
}
