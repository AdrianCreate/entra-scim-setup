package com.adrian.entrascimsetup.graph;

/** A failed Graph call, with its category and diagnostics. */
public class GraphApiException extends RuntimeException {

    private final GraphErrorCategory category;
    private final GraphDiagnosticContext context;

    public GraphApiException(GraphErrorCategory category, GraphDiagnosticContext context, Throwable cause) {
        super(describe(category, context), cause);
        this.category = category;
        this.context = context;
    }

    public GraphErrorCategory getCategory() {
        return category;
    }

    public GraphDiagnosticContext getContext() {
        return context;
    }

    /**
     * Whether the failure may go away by itself. This does not mean it is safe to send again: a POST
     * that timed out may still have created the object, so look it up before repeating a create.
     *
     * @param allowPropagationLag true only when calling an object we have just created
     * @see GraphErrorCategory#TRANSIENT_PROPAGATION
     */
    public boolean isRetryable(boolean allowPropagationLag) {
        return switch (category) {
            case TRANSIENT_INFRA -> true;
            case TRANSIENT_PROPAGATION -> allowPropagationLag;
            case PERMANENT_AUTH, PERMANENT_PERMISSION, PERMANENT_LICENSE_OR_INPUT, PERMANENT_OTHER -> false;
        };
    }

    private static String describe(GraphErrorCategory category, GraphDiagnosticContext context) {
        String status = context.httpStatus() == null ? "no response" : "HTTP " + context.httpStatus();
        return "Graph %s %s failed: %s, code=%s, message=%s [%s, request-id=%s, client-request-id=%s]".formatted(
                context.httpMethod(), context.endpointPath(), status, context.errorCode(), context.errorMessage(),
                category, context.requestId(), context.clientRequestId());
    }
}
