package com.adrian.entrascimsetup.scim;

import org.springframework.http.HttpStatus;

/** A SCIM request we refuse. The message is sent to the caller. */
class ScimException extends RuntimeException {

    private final HttpStatus status;
    private final String scimType;

    /** @param scimType error keyword from RFC 7644 such as "uniqueness", or null if none fits */
    ScimException(HttpStatus status, String scimType, String detail) {
        super(detail);
        this.status = status;
        this.scimType = scimType;
    }

    static ScimException badRequest(String scimType, String detail) {
        return new ScimException(HttpStatus.BAD_REQUEST, scimType, detail);
    }

    static ScimException userNotFound(String id) {
        return new ScimException(HttpStatus.NOT_FOUND, null, "User " + id + " not found");
    }

    HttpStatus getStatus() {
        return status;
    }

    String getScimType() {
        return scimType;
    }
}
