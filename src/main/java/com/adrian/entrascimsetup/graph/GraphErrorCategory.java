package com.adrian.entrascimsetup.graph;

/** What kind of failure a Graph call hit, which decides whether waiting and retrying can help. */
public enum GraphErrorCategory {

    /** Throttling, server trouble, network trouble or a concurrent write. Can happen on any call. */
    TRANSIENT_INFRA,

    /**
     * The object may exist but not be visible everywhere yet. Entra copies new objects between
     * servers, so a call right after creation can answer 404, or 401 without a real reason.
     *
     * <p>The same answers also mean "this really does not exist" or "you really are not allowed".
     * So this is only worth retrying when we have just created the object.
     */
    TRANSIENT_PROPAGATION,

    /** The access token is missing, expired or malformed. The admin must sign in again. */
    PERMANENT_AUTH,

    /** Signed in, but without the needed permission, consent or role. */
    PERMANENT_PERMISSION,

    /** Graph rejected the request itself, or the tenant lacks the licence for it. */
    PERMANENT_LICENSE_OR_INPUT,

    /** Anything else that retrying will not fix. */
    PERMANENT_OTHER
}
