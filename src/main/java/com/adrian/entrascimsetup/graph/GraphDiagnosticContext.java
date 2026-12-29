package com.adrian.entrascimsetup.graph;

/**
 * Everything needed to investigate a failed Graph call or open a Microsoft support ticket.
 * Any field Graph did not send is null.
 *
 * @param httpStatus        null if no response arrived (network error or timeout)
 * @param errorCode         Graph {@code error.code}
 * @param errorMessage      Graph {@code error.message}, or the start of the body if it was not Graph JSON
 * @param innerError        Graph {@code error.innerError} as JSON text
 * @param requestId         Microsoft's id for the call
 * @param clientRequestId   the id we generated for the call
 * @param agsDiagnostic     {@code x-ms-ags-diagnostic} header: which Microsoft server answered
 * @param retryAfterSeconds how long Graph asked us to wait
 * @param endpointPath      path without the query string
 */
public record GraphDiagnosticContext(
        Integer httpStatus,
        String errorCode,
        String errorMessage,
        String innerError,
        String requestId,
        String clientRequestId,
        String agsDiagnostic,
        Long retryAfterSeconds,
        String endpointPath,
        String httpMethod) {
}
