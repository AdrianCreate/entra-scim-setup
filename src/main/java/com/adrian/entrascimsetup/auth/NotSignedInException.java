package com.adrian.entrascimsetup.auth;

import com.adrian.entrascimsetup.graph.GraphApiException;
import com.adrian.entrascimsetup.graph.GraphDiagnosticContext;
import com.adrian.entrascimsetup.graph.GraphErrorCategory;

/** Thrown before a Graph call is sent, when there is no usable token. Never retried. */
public class NotSignedInException extends GraphApiException {

    private static final String MESSAGE = "Not signed in, or the sign-in has expired. Open /auth/login to sign in.";

    public NotSignedInException() {
        super(GraphErrorCategory.PERMANENT_AUTH, new GraphDiagnosticContext(
                null, "NotSignedIn", MESSAGE, null, null, null, null, null, null, null), null);
    }

    /** The inherited text describes a failed request, but here no request was made. */
    @Override
    public String getMessage() {
        return MESSAGE;
    }
}
