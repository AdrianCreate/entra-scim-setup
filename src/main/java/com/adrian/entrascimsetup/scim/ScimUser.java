package com.adrian.entrascimsetup.scim;

import java.time.Instant;

/**
 * A user that Entra sent us.
 *
 * @param id         our own ID; Entra remembers it and uses it in later requests
 * @param externalId Entra's second name for the person. By default the mail nickname, not the Object ID, so
 *                   it can change; use id to identify a user
 * @param userName   usually the sign-in name; unique, ignoring upper and lower case
 * @param active     false means the person has lost access but is not deleted
 */
record ScimUser(
        String id,
        String externalId,
        String userName,
        String displayName,
        String givenName,
        String familyName,
        String email,
        boolean active,
        Instant createdAt,
        Instant updatedAt) {
}
