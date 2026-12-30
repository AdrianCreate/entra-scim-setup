package com.adrian.entrascimsetup.scim;

import java.time.Instant;

/**
 * One request to our SCIM receiver. Never contains headers, the query string or the token.
 *
 * @param operation  what was attempted; httpStatus tells whether it worked
 * @param userName   the user concerned, or the one searched for
 */
record ScimEvent(
        Instant timestamp,
        String method,
        String path,
        Operation operation,
        String userId,
        String userName,
        Boolean active,
        int httpStatus) {

    enum Operation {
        /**
         * A search that found nobody. Entra does this for "Test Connection" and also before it creates
         * a user; the two look the same to us.
         */
        PROBE,
        READ,
        CREATE,
        UPDATE,
        /** The user was active and no longer is. */
        DEACTIVATE,
        DELETE,
        AUTH_FAILED
    }
}
