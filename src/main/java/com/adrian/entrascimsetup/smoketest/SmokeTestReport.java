package com.adrian.entrascimsetup.smoketest;

import com.adrian.entrascimsetup.graph.GraphDiagnosticContext;
import java.util.List;

/** @param passed true if the checks the setup depends on worked; organization and licenses are optional */
record SmokeTestReport(
        boolean passed,
        Check<User> signedInUser,
        Check<Template> nonGalleryTemplate,
        Check<List<Organization>> organization,
        Check<List<License>> licenses) {

    enum Status { OK, NOT_PERMITTED, FAILED }

    /** One check: either data, or the reason it is missing. */
    record Check<T>(Status status, T data, Problem problem) {
    }

    record Problem(Integer httpStatus, String code, String message, String requestId) {

        static Problem from(GraphDiagnosticContext context) {
            return new Problem(context.httpStatus(), context.errorCode(), context.errorMessage(), context.requestId());
        }
    }

    record User(String displayName, String userPrincipalName) {
    }

    record Template(String id, String displayName, List<String> supportedProvisioningTypes) {
    }

    record Organization(String id, String displayName) {
    }

    record License(String skuPartNumber, String capabilityStatus) {
    }
}
