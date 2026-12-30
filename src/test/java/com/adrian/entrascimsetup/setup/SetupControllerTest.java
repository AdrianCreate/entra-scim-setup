package com.adrian.entrascimsetup.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.adrian.entrascimsetup.MockMicrosoft;
import java.net.SocketTimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Only requests announced with {@code expect} are allowed: any other call, such as an unwanted delete, fails. */
@SpringBootTest(properties = {
        "app.resource-prefix=adrian-",
        "entra.tenant-id=test-tenant",
        "entra.client-id=" + SetupControllerTest.SIGN_IN_APP_ID,
        "entra.client-secret=test-secret",
        "entra.redirect-uri=http://localhost:8080/auth/callback",
        "entra.non-gallery-template-id=template-1",
        "graph.base-url=https://graph.invalid/v1.0",
        "scim.public-base-url=https://scim.invalid",
        "scim.target-domain="
})
@AutoConfigureMockMvc
@Import(MockMicrosoft.class)
class SetupControllerTest {

    static final String SIGN_IN_APP_ID = "sign-in-app-id";

    private static final String SEARCH_SPS =
            "/servicePrincipals?$filter=displayName%20eq%20'adrian-scim-app'&$select=id,appId,displayName,appRoles";
    private static final String SEARCH_APPS =
            "/applications?$filter=displayName%20eq%20'adrian-scim-app'&$select=id,appId,displayName";
    private static final String TEMPLATE = "/applicationTemplates/template-1";
    private static final String INSTANTIATE = TEMPLATE + "/instantiate";
    private static final String READ_SP = "/servicePrincipals/sp-1?$select=id,appId,displayName,appRoles";
    private static final String READ_APP = "/applications(appId='app-id-1')?$select=id,appId,displayName";

    private static final String OUR_SP = """
            {"id": "sp-1", "appId": "app-id-1", "displayName": "adrian-scim-app", "appRoles": [
              {"id": "role-b", "value": null, "displayName": "msiam_access", "isEnabled": true,
               "allowedMemberTypes": ["User"]},
              {"id": "role-a", "value": null, "displayName": "User", "isEnabled": true,
               "allowedMemberTypes": ["User"]}]}""";
    private static final String OUR_APP = object("app-1", "app-id-1", "adrian-scim-app");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private MockRestServiceServer microsoft;

    @BeforeEach
    void reset() {
        microsoft.reset();
    }

    @AfterEach
    void allExpectedCallsWereMade() {
        microsoft.verify();
    }

    // ---- find or create ----

    @Test
    void createsTheAppAndWaitsUntilItIsUsable() throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, found());
        expect(HttpMethod.GET, TEMPLATE, template("sync"));
        microsoft.expect(requestTo("https://graph.invalid/v1.0" + INSTANTIATE))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"displayName\": \"adrian-scim-app\"}"))
                .andRespond(createdApp());
        expect(HttpMethod.GET, READ_SP, error(404, "Request_ResourceNotFound"));
        expect(HttpMethod.GET, READ_SP, error(401, "UnknownError"));
        expect(HttpMethod.GET, READ_SP, json(OUR_SP));
        expect(HttpMethod.GET, SEARCH_SPS, found()); // the search lags behind
        expect(HttpMethod.GET, SEARCH_SPS, found(OUR_SP));

        runAppStep()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(true))
                .andExpect(jsonPath("$.applicationObjectId").value("app-1"))
                .andExpect(jsonPath("$.servicePrincipalId").value("sp-1"))
                .andExpect(jsonPath("$.appId").value("app-id-1"))
                .andExpect(jsonPath("$.displayName").value("adrian-scim-app"))
                .andExpect(jsonPath("$.readinessAttempts").value(3))
                .andExpect(jsonPath("$.appRoles[0].displayName").value("msiam_access"))
                .andExpect(jsonPath("$.appRoles[1].id").value("role-a"));
    }

    @Test
    void reusesAnExistingApp() throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, found(OUR_SP));
        expect(HttpMethod.GET, READ_APP, json(OUR_APP));

        runAppStep()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(false))
                .andExpect(jsonPath("$.applicationObjectId").value("app-1"))
                .andExpect(jsonPath("$.servicePrincipalId").value("sp-1"))
                .andExpect(jsonPath("$.readinessAttempts").value(0))
                .andExpect(jsonPath("$.appRoles", hasSize(2)));
    }

    @Test
    void stopsWhenSeveralAppsMatch() throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, found(OUR_SP, object("sp-2", "app-id-2", "adrian-scim-app")));

        runAppStep()
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("duplicate_apps"))
                .andExpect(jsonPath("$.message").value(allOf(containsString("sp-1"), containsString("sp-2"))));
    }

    @Test
    void neverReusesTheSignInAppOrSomeoneElsesApp() throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, found(
                object("sp-7", SIGN_IN_APP_ID, "adrian-scim-app"),
                object("sp-8", "app-id-8", "Adrian-Scim-App"),
                object("sp-9", "app-id-9", "scim-app")));
        // Going on to the template proves that none of them was picked.
        expect(HttpMethod.GET, TEMPLATE, error(403, "Authorization_RequestDenied"));

        runAppStep().andExpect(status().isBadGateway());
    }

    @Test
    void missingPermissionToCreateFailsAtOnceWithDiagnostics() throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, found());
        expect(HttpMethod.GET, TEMPLATE, template("sync"));
        expect(HttpMethod.POST, INSTANTIATE, error(403, "Authorization_RequestDenied"));

        runAppStep()
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("Authorization_RequestDenied"))
                .andExpect(jsonPath("$.category").value("PERMANENT_PERMISSION"))
                .andExpect(jsonPath("$.operation").value("create app"))
                .andExpect(jsonPath("$.graph.httpStatus").value(403))
                .andExpect(jsonPath("$.graph.requestId").value("req-1"))
                .andExpect(jsonPath("$.attempts", hasSize(1)));
    }

    @Test
    void aTimedOutCreateIsNotRepeated() throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, found());
        expect(HttpMethod.GET, TEMPLATE, template("sync"));
        expect(HttpMethod.POST, INSTANTIATE, withException(new SocketTimeoutException("timed out")));

        expectUnknownOutcome();
    }

    @Test
    void aCreateThatEndedInAServerErrorIsNotRepeated() throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, found());
        expect(HttpMethod.GET, TEMPLATE, template("sync"));
        expect(HttpMethod.POST, INSTANTIATE, error(503, "ServiceUnavailable"));

        expectUnknownOutcome();
    }

    @Test
    void aThrottledCreateIsRepeated() throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, found());
        expect(HttpMethod.GET, TEMPLATE, template("sync"));
        expect(HttpMethod.POST, INSTANTIATE, error(429, "TooManyRequests"));
        expect(HttpMethod.POST, INSTANTIATE, createdApp());
        expect(HttpMethod.GET, READ_SP, json(OUR_SP));
        expect(HttpMethod.GET, SEARCH_SPS, found(OUR_SP));

        runAppStep().andExpect(status().isOk()).andExpect(jsonPath("$.created").value(true));
    }

    @Test
    void reportsEveryAttemptWhenTheNewAppNeverBecomesReadable() throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, found());
        expect(HttpMethod.GET, TEMPLATE, template("sync"));
        expect(HttpMethod.POST, INSTANTIATE, createdApp());
        for (int i = 0; i < 3; i++) {
            expect(HttpMethod.GET, READ_SP, error(401, "UnknownError"));
        }

        runAppStep()
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.stopReason").value("REPEATED_UNKNOWN_401"))
                .andExpect(jsonPath("$.attempts", hasSize(3)));
    }

    @Test
    void createsNothingIfTheTemplateHasNoProvisioning() throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, found());
        expect(HttpMethod.GET, TEMPLATE, template("other"));

        runAppStep().andExpect(status().isBadGateway()).andExpect(jsonPath("$.error").value("unsuitable_template"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}"})
    void createsNothingIfTheSearchAnswerIsUnclear(String body) throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, json(body));

        runAppStep().andExpect(status().isBadGateway()).andExpect(jsonPath("$.error").value("unexpected_response"));
    }

    @Test
    void bothEndpointsRequireSignIn() throws Exception {
        mvc.perform(post("/api/entra/steps/app"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("NotSignedIn"));
        mvc.perform(delete("/api/entra/cleanup"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("NotSignedIn"));
    }

    @Test
    void quotesInFiltersAreDoubled() {
        assertThat(EnterpriseAppDirectory.escapeQuotes("adrian-o'brien")).isEqualTo("adrian-o''brien");
    }

    // ---- cleanup ----

    @Test
    void cleanupDeletesTheAppAndAcceptsThatTheServicePrincipalWentWithIt() throws Exception {
        expect(HttpMethod.GET, SEARCH_APPS, found(OUR_APP));
        expect(HttpMethod.GET, SEARCH_SPS, found(OUR_SP));
        expect(HttpMethod.DELETE, "/applications/app-1", withNoContent());
        expect(HttpMethod.DELETE, "/servicePrincipals/sp-1", error(404, "Request_ResourceNotFound"));

        runCleanup()
                .andExpect(jsonPath("$.complete").value(true))
                .andExpect(jsonPath("$.items[0].type").value("application"))
                .andExpect(jsonPath("$.items[0].outcome").value("DELETED"))
                .andExpect(jsonPath("$.items[1].type").value("servicePrincipal"))
                .andExpect(jsonPath("$.items[1].outcome").value("ALREADY_GONE"));
    }

    @Test
    void cleanupDeletesALeftoverServicePrincipal() throws Exception {
        expect(HttpMethod.GET, SEARCH_APPS, found());
        expect(HttpMethod.GET, SEARCH_SPS, found(OUR_SP));
        expect(HttpMethod.DELETE, "/servicePrincipals/sp-1", withNoContent());

        runCleanup().andExpect(jsonPath("$.items[0].outcome").value("DELETED"));
    }

    @Test
    void cleanupWithNothingToDeleteSucceeds() throws Exception {
        expect(HttpMethod.GET, SEARCH_APPS, found());
        expect(HttpMethod.GET, SEARCH_SPS, found());

        runCleanup()
                .andExpect(jsonPath("$.complete").value(true))
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void cleanupNeverDeletesTheSignInApp() throws Exception {
        expect(HttpMethod.GET, SEARCH_APPS, found(object("app-7", SIGN_IN_APP_ID, "adrian-scim-app")));
        expect(HttpMethod.GET, SEARCH_SPS, found(
                object("sp-7", SIGN_IN_APP_ID.toUpperCase(), "adrian-scim-app"),
                "{\"id\": \"sp-8\", \"displayName\": \"adrian-scim-app\"}")); // no appId: cannot tell

        runCleanup()
                .andExpect(jsonPath("$.items[0].outcome").value("SKIPPED"))
                .andExpect(jsonPath("$.items[0].detail").value(containsString("sign-in")))
                .andExpect(jsonPath("$.items[1].outcome").value("SKIPPED"))
                .andExpect(jsonPath("$.items[2].outcome").value("SKIPPED"));
    }

    /**
     * The other candidate's "scim-app" must be judged by the name Graph returned. If that name were first
     * passed through {@code prefixed()}, it would become "adrian-scim-app" and be deleted.
     */
    @Test
    void cleanupNeverDeletesObjectsWithoutOurExactName() throws Exception {
        expect(HttpMethod.GET, SEARCH_APPS, found(
                object("app-9", "app-id-9", "scim-app"),
                object("app-8", "app-id-8", "Adrian-scim-app"),
                object("app-6", "app-id-6", "adrian-scim-setup-portal")));
        expect(HttpMethod.GET, SEARCH_SPS, found(object("sp-9", "app-id-9", "scim-app")));

        runCleanup()
                .andExpect(jsonPath("$.items", hasSize(4)))
                .andExpect(jsonPath("$.items[?(@.outcome != 'SKIPPED')]", hasSize(0)))
                .andExpect(jsonPath("$.items[0].detail").value(containsString("must start with 'adrian-'")));
    }

    @Test
    void cleanupReportsAFailureAndStillTriesTheRest() throws Exception {
        expect(HttpMethod.GET, SEARCH_APPS, found(OUR_APP));
        expect(HttpMethod.GET, SEARCH_SPS, found(OUR_SP));
        expect(HttpMethod.DELETE, "/applications/app-1", error(403, "Authorization_RequestDenied"));
        expect(HttpMethod.DELETE, "/servicePrincipals/sp-1", withNoContent());

        runCleanup()
                .andExpect(jsonPath("$.complete").value(false))
                .andExpect(jsonPath("$.items[0].outcome").value("FAILED"))
                .andExpect(jsonPath("$.items[0].detail").value(containsString("Authorization_RequestDenied")))
                .andExpect(jsonPath("$.items[1].outcome").value("DELETED"));
    }

    private void expectUnknownOutcome() throws Exception {
        runAppStep()
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("create_outcome_unknown"))
                .andExpect(jsonPath("$.graph.endpointPath").value("/v1.0" + INSTANTIATE));
    }

    private ResultActions runAppStep() throws Exception {
        return mvc.perform(post("/api/entra/steps/app").session(MockMicrosoft.signedInSession()));
    }

    private ResultActions runCleanup() throws Exception {
        return mvc.perform(delete("/api/entra/cleanup").session(MockMicrosoft.signedInSession()))
                .andExpect(status().isOk());
    }

    private void expect(HttpMethod method, String path, ResponseCreator response) {
        microsoft.expect(requestTo("https://graph.invalid/v1.0" + path))
                .andExpect(method(method))
                .andRespond(response);
    }

    private static ResponseCreator json(String body) {
        return withSuccess(body, MediaType.APPLICATION_JSON);
    }

    private static ResponseCreator found(String... objects) {
        return json("{\"value\": [" + String.join(",", objects) + "]}");
    }

    private static String object(String id, String appId, String displayName) {
        return "{\"id\": \"%s\", \"appId\": \"%s\", \"displayName\": \"%s\"}".formatted(id, appId, displayName);
    }

    private static ResponseCreator template(String provisioningType) {
        return json("{\"id\": \"template-1\", \"displayName\": \"Custom\", \"supportedProvisioningTypes\": [\"%s\"]}"
                .formatted(provisioningType));
    }

    private static ResponseCreator createdApp() {
        return withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                .body("{\"application\": " + OUR_APP + ", \"servicePrincipal\": " + OUR_SP + "}");
    }

    private static ResponseCreator error(int status, String code) {
        return withStatus(HttpStatus.valueOf(status)).header("request-id", "req-1")
                .body("{\"error\": {\"code\": \"%s\", \"message\": \"some message\"}}".formatted(code));
    }
}
