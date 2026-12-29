package com.adrian.entrascimsetup.smoketest;

import com.adrian.entrascimsetup.config.EntraProperties;
import com.adrian.entrascimsetup.config.RetryProperties;
import com.adrian.entrascimsetup.graph.GraphApiException;
import com.adrian.entrascimsetup.graph.GraphErrorCategory;
import com.adrian.entrascimsetup.graph.MicrosoftGraphClient;
import com.adrian.entrascimsetup.retry.GraphOperationException;
import com.adrian.entrascimsetup.retry.GraphRetryExecutor;
import com.adrian.entrascimsetup.smoketest.SmokeTestReport.Check;
import com.adrian.entrascimsetup.smoketest.SmokeTestReport.License;
import com.adrian.entrascimsetup.smoketest.SmokeTestReport.Organization;
import com.adrian.entrascimsetup.smoketest.SmokeTestReport.Problem;
import com.adrian.entrascimsetup.smoketest.SmokeTestReport.Status;
import com.adrian.entrascimsetup.smoketest.SmokeTestReport.Template;
import com.adrian.entrascimsetup.smoketest.SmokeTestReport.User;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

/** Checks sign-in and Graph access against the real tenant. Sends GET requests only. */
@Service
class SmokeTestService {

    private final MicrosoftGraphClient graph;
    private final GraphRetryExecutor retry;
    private final RetryProperties retryProperties;
    private final EntraProperties entra;

    SmokeTestService(MicrosoftGraphClient graph, GraphRetryExecutor retry, RetryProperties retryProperties,
                     EntraProperties entra) {
        this.graph = graph;
        this.retry = retry;
        this.retryProperties = retryProperties;
        this.entra = entra;
    }

    private record Organizations(List<Organization> value) {
    }

    private record Licenses(List<License> value) {
    }

    /** @throws GraphOperationException only if the admin is not signed in; other failures are in the report */
    SmokeTestReport run() {
        Check<User> user = check("read signed-in user",
                () -> graph.get("/me?$select=displayName,userPrincipalName", User.class));
        // By ID, because that is how Microsoft documents this template. Its name is not documented.
        Check<Template> template = check("read non-gallery template",
                () -> graph.get("/applicationTemplates/{id}", Template.class, entra.nonGalleryTemplateId()));
        Check<List<Organization>> organization = check("read organization",
                () -> graph.get("/organization?$select=id,displayName", Organizations.class).value());
        Check<List<License>> licenses = check("read licenses",
                () -> graph.get("/subscribedSkus?$select=skuPartNumber,capabilityStatus", Licenses.class).value());

        boolean passed = user.status() == Status.OK && template.status() == Status.OK;
        return new SmokeTestReport(passed, user, template, organization, licenses);
    }

    private <T> Check<T> check(String name, Supplier<T> action) {
        try {
            return new Check<>(Status.OK, retry.execute(name, retryProperties.standard(), action), null);
        } catch (GraphOperationException e) {
            GraphApiException error = e.getLastError();
            if (error.getCategory() == GraphErrorCategory.PERMANENT_AUTH) {
                throw e; // no other check can work either
            }
            Status status = error.getCategory() == GraphErrorCategory.PERMANENT_PERMISSION
                    ? Status.NOT_PERMITTED : Status.FAILED;
            return new Check<>(status, null, Problem.from(error.getContext()));
        }
    }
}
