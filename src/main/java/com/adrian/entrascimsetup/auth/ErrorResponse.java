package com.adrian.entrascimsetup.auth;

/** Error body returned to the browser. */
public record ErrorResponse(String error, String message) {
}
