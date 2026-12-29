package com.adrian.entrascimsetup.auth;

import org.springframework.http.HttpStatus;

/** A sign-in that did not complete. The message is safe to show to the admin. */
class SignInException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;

    SignInException(HttpStatus status, String errorCode, String message) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }

    HttpStatus getStatus() {
        return status;
    }

    String getErrorCode() {
        return errorCode;
    }
}
