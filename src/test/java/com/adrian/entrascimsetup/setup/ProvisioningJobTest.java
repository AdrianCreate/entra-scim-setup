package com.adrian.entrascimsetup.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.adrian.entrascimsetup.MockMicrosoft;
import com.adrian.entrascimsetup.config.ScimProperties;
import com.adrian.entrascimsetup.scim.ScimTokenService;
import com.jayway.jsonpath.JsonPath;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.ResultActions;

@ExtendWith(OutputCaptureExtension.class)
class ProvisioningJobTest extends SetupEndpointTestBase {

    private static final String SYNC = "/servicePrincipals/sp-1/synchronization";
    private static final String JOBS = SYNC + "/jobs";
    private static final String JOB = JOBS + "/scim.job-1";
    private static final String USER_ID = "aaaaaaaa-0000-4000-8000-000000000001";

    /** {0} and {1} are the switches of the group and the user mapping. Contains fields we do not know. */
    private static final String SCHEMA = """
            {"@odata.context": "ctx", "id": "schema-1", "version": "v1", "futureField": {"a": [1, 2.5, null]},
             "directories": [{"name": "customappsso", "objects": []}],
             "synchronizationRules": [
               {"id": "rule-groups", "name": "GROUP", "priority": 1, "futureRuleField": true, "objectMappings": [
                 {"enabled": {0}, "sourceObjectName": "Group", "flowTypes": "Add, Update, Delete",
                  "targetObjectName": "urn:ietf:params:scim:schemas:core:2.0:Group", "attributeMappings": []}]},
               {"id": "rule-users", "name": "USER", "priority": 2, "objectMappings": [
                 {"enabled": {1}, "sourceObjectName": "User", "scope": null,
                  "targetObjectName": "urn:ietf:params:scim:schemas:core:2.0:User", "attributeMappings": [
                    {"targetAttributeName": "userName", "source": {"expression": "[userPrincipalName]"}},
                    {"targetAttributeName": "active", "source": {}}]}]}]}""";

    @Autowired
    private ScimTokenService tokens;

    private final List<String> calls = new ArrayList<>();
    private String sentToken;

    @Test
    void setsUpANewJobFromStartToFinish(CapturedOutput output) throws Exception {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found());
        expectCall(HttpMethod.POST, JOBS, "{\"templateId\": \"scim\"}", error(401, "UnknownError"));
        expectCall(HttpMethod.POST, JOBS, "{\"templateId\": \"scim\"}", created(job("Disabled", "NotConfigured")));
        expectCall(HttpMethod.GET, JOB, error(404, "ResourceNotFound"));
        expectCall(HttpMethod.GET, JOB, json(job("Disabled", "NotConfigured")));
        expectCall(HttpMethod.GET, JOBS, found(job("Disabled", "NotConfigured")));
        expectConnectionTest(withNoContent());
        expectSecrets(withNoContent());
        expectCall(HttpMethod.GET, JOB + "/schema", json(schema(true, true)));
        expectCall(HttpMethod.PUT, JOB + "/schema", schema(false, true), withNoContent());
        expectCall(HttpMethod.POST, JOB + "/start", withNoContent());

        String body = runJobStep()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provisioningJob.servicePrincipalId").value("sp-1"))
                .andExpect(jsonPath("$.provisioningJob.jobId").value("scim.job-1"))
                .andExpect(jsonPath("$.provisioningJob.jobCreated").value(true))
                .andExpect(jsonPath("$.provisioningJob.jobReadinessAttempts").value(2))
                .andExpect(jsonPath("$.provisioningJob.credentialsValidated").value(true))
                .andExpect(jsonPath("$.provisioningJob.userRuleId").value("rule-users"))
                .andExpect(jsonPath("$.provisioningJob.disabledGroupSync").value(true))
                .andExpect(jsonPath("$.provisioningJob.mappedUserAttributes[0]").value("userName"))
                .andExpect(jsonPath("$.provisioningJob.mappedUserAttributes[1]").value("active"))
                .andExpect(jsonPath("$.provisioningJob.jobStarted").value(true))
                .andExpect(jsonPath("$.provisioningJob.alreadyRunning").value(false))
                .andExpect(jsonPath("$.scimToken.configured").value(true))
                .andReturn().getResponse().getContentAsString();

        // The mock server does not check the order by itself. Nothing may be sent before it is safe to.
        assertThat(calls.subList(calls.indexOf("POST " + JOB + "/validateCredentials"), calls.size())).containsExactly(
                "POST " + JOB + "/validateCredentials", "PUT " + SYNC + "/secrets",
                "GET " + JOB + "/schema", "PUT " + JOB + "/schema", "POST " + JOB + "/start");
        assertThat(tokens.isValid(sentToken)).as("Entra got the token our receiver accepts").isTrue();
        assertThat(body).doesNotContain(sentToken);
        assertThat(output).contains("Saved the SCIM address").doesNotContain(sentToken);
    }

    @Test
    void aRunningJobIsNeitherCreatedNorStartedAgain() throws Exception {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found("{\"id\": \"other\", \"templateId\": \"aws\"}",
                job("Active", "Active").replace("\"scim\"", "\"SCIM\"")));
        expectConnectionTest(withNoContent());
        expectSecrets(withNoContent());
        expectCall(HttpMethod.GET, JOB + "/schema", json(schema(false, true))); // nothing to change, so no PUT

        runJobStep()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provisioningJob.jobCreated").value(false))
                .andExpect(jsonPath("$.provisioningJob.jobReadinessAttempts").value(0))
                .andExpect(jsonPath("$.provisioningJob.disabledGroupSync").value(false))
                .andExpect(jsonPath("$.provisioningJob.jobStarted").value(false))
                .andExpect(jsonPath("$.provisioningJob.alreadyRunning").value(true));
    }

    /** Happens to us when the tunnel or token changed: the job stays "Active", but hardly runs. */
    @ParameterizedTest
    @CsvSource({"Active, Quarantine", "Paused, Paused", "Disabled, NotRun"})
    void aJobThatIsNotRunningNormallyIsStarted(String state, String code) throws Exception {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found(job(state, code)));
        expectConnectionTest(withNoContent());
        expectSecrets(withNoContent());
        expectCall(HttpMethod.GET, JOB + "/schema", json(schema(false, true)));
        expectCall(HttpMethod.POST, JOB + "/start", withNoContent());

        runJobStep().andExpect(status().isOk()).andExpect(jsonPath("$.provisioningJob.jobStarted").value(true));
    }

    @Test
    void switchesTheUserMappingOn() throws Exception {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found(job("Active", "Active")));
        expectConnectionTest(withNoContent());
        expectSecrets(withNoContent());
        expectCall(HttpMethod.GET, JOB + "/schema", json(schema(false, false)));
        expectCall(HttpMethod.PUT, JOB + "/schema", schema(false, true), withNoContent());

        runJobStep().andExpect(status().isOk());
    }

    @Test
    void aFailedConnectionTestStopsBeforeTheStartAndSaysWhatToCheck(CapturedOutput output) throws Exception {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found(job("Disabled", "NotRun")));
        expectConnectionTest(error(400, "CredentialsMissing"));

        String body = runJobStep()
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("scim_connection_failed"))
                .andExpect(jsonPath("$.message").value(allOf(containsString("https://scim.invalid/scim/v2"),
                        containsString("tunnel"), containsString("token"), containsString("some message"))))
                .andExpect(jsonPath("$.graph.errorCode").value("CredentialsMissing"))
                .andExpect(jsonPath("$.graph.requestId").value("req-1"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(sentToken);
        assertThat(output).doesNotContain(sentToken);
    }

    @Test
    void aMissingPermissionIsNotBlamedOnTheTunnel() throws Exception {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found(job("Disabled", "NotRun")));
        expectConnectionTest(error(403, "Authorization_RequestDenied"));

        runJobStep()
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("Authorization_RequestDenied"))
                .andExpect(jsonPath("$.category").value("PERMANENT_PERMISSION"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theTokenIsMaskedIfGraphRepeatsIt(boolean whenTesting, CapturedOutput output) throws Exception {
        ResponseCreator repeatsToken = request -> error(400, "Bad: " + sentToken).createResponse(request);
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found(job("Disabled", "NotRun")));
        expectConnectionTest(whenTesting ? repeatsToken : withNoContent());
        if (!whenTesting) {
            expectSecrets(repeatsToken);
        }

        String body = runJobStep().andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.graph.errorCode").value("Bad: ****"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(sentToken);
        assertThat(output).contains("Bad: ****").doesNotContain(sentToken);
    }

    @Test
    void aTimedOutJobCreateIsNotRepeated() throws Exception {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found());
        expectCall(HttpMethod.POST, JOBS, withException(new SocketTimeoutException("timed out")));

        runJobStep().andExpect(status().isBadGateway()).andExpect(jsonPath("$.error").value("create_outcome_unknown"));
    }

    @Test
    void stopsWhenSeveralScimJobsExist() throws Exception {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found(job("Active", "Active"), job("Active", "Active")));

        runJobStep().andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("duplicate_jobs"));
    }

    @Test
    void stopsWhenTheSchemaHasNoUserRule() throws Exception {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found(job("Disabled", "NotRun")));
        expectConnectionTest(withNoContent());
        expectSecrets(withNoContent());
        expectCall(HttpMethod.GET, JOB + "/schema", json("{\"synchronizationRules\": []}"));

        runJobStep().andExpect(status().isBadGateway()).andExpect(jsonPath("$.error").value("no_user_rule"));
    }

    @Test
    void withoutTheAppNothingIsCreatedAndTheOldTokenStaysValid() throws Exception {
        String token = tokens.generateAndActivate().token();
        expectCall(HttpMethod.GET, SEARCH_SPS, found());

        runJobStep().andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("app_missing"));

        assertThat(tokens.isValid(token)).isTrue();
    }

    // ---- public address ----

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "http://x.trycloudflare.com", "https://localhost:8080", "https://LOCALHOST",
            "https://app.localhost", "https://127.0.0.1", "https://[::1]:8443", "https://0.0.0.0", "https://192.168.1.5",
            "https://10.0.0.1", "https://my-pc", "https://my-pc.local", "https://", "not a url", "ftp://example.com"})
    void addressesThatMicrosoftCannotReachAreRefused(String url) {
        assertThat(ProvisioningJobService.isPublicHttps(url)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://x.trycloudflare.com", "https://example.com:8443/scim/v2", "https://20.1.2.3"})
    void publicAddressesAreAccepted(String url) {
        assertThat(ProvisioningJobService.isPublicHttps(url)).isTrue();
    }

    /** Without a Graph client, any call to Graph would end in a NullPointerException. */
    @Test
    void aLocalAddressIsRefusedBeforeAnyCallToGraph() {
        ProvisioningJobService service = new ProvisioningJobService(null, null, null, null, null,
                new ScimProperties("https://localhost:8080", ""), null);

        assertThatThrownBy(() -> service.setUp(null, "fake-secret"))
                .isInstanceOf(SetupStepException.class)
                .hasMessageContaining("SCIM_PUBLIC_BASE_URL")
                .hasMessageNotContaining("fake-secret");
    }

    // ---- on demand ----

    @Test
    void provisionsOneUserOnDemand() throws Exception {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found(job("Active", "Active")));
        expectCall(HttpMethod.GET, JOB + "/schema", json(schema(false, true)));
        expectCall(HttpMethod.POST, JOB + "/provisionOnDemand", """
                {"parameters": [{"ruleId": "rule-users",
                                 "subjects": [{"objectId": "%s", "objectTypeName": "User"}]}]}""".formatted(USER_ID),
                json("""
                        {"key": "{\\"result\\":\\"Success\\",\\"details\\":{}}",
                         "value": "{\\"provisioningSteps\\":[{\\"name\\":\\"EntryExportAdd\\",\\"type\\":\\"Export\\",\
                        \\"status\\":\\"Success\\",\\"description\\":\\"User was created\\"}],\
                        \\"modifiedProperties\\":[{\\"newValue\\":\\"personal data\\"}]}"}"""));

        runOnDemand("{\"userObjectId\": \"" + USER_ID + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("Success"))
                .andExpect(jsonPath("$.errorCode").isEmpty())
                .andExpect(jsonPath("$.steps", hasSize(1)))
                .andExpect(jsonPath("$.steps[0].name").value("EntryExportAdd"))
                .andExpect(jsonPath("$.steps[0].status").value("Success"))
                .andExpect(jsonPath("$.steps[0].description").value("User was created"))
                .andExpect(content -> assertThat(content.getResponse().getContentAsString())
                        .doesNotContain("personal data"));
    }

    @Test
    void reportsWhyAUserWasSkipped() throws Exception {
        expectOnDemandAnswer("""
                {"key": "{\\"result\\":\\"Skipped\\",\\"details\\":{\\"errorCode\\":\\"NotEffectivelyEntitled\\",\
                \\"errorMessage\\":\\"The user is not assigned\\"}}", "value": "cut off {"}""");

        runOnDemand("{\"userObjectId\": \"" + USER_ID + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("Skipped"))
                .andExpect(jsonPath("$.errorCode").value("NotEffectivelyEntitled"))
                .andExpect(jsonPath("$.description").value("The user is not assigned"))
                .andExpect(jsonPath("$.steps", hasSize(0)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '\'', value = {
            "''|sent no result",
            "{}|Its fields: []",
            "{\"other\": 1}|Its fields: [other]",
            "{\"key\": \"not json\", \"value\": null}|key: \"not json\"",
            // What Entra really sent on 2026-12-30
            "{\"key\": \"Microsoft.ActiveDirectory.Connector.DataContracts.ProvisioningLogs.StatusInfo\", \"value\": \"{}\"}"
                    + "|Look at /api/scim/users",
            "{\"key\": \"x\", \"value\": \"[\\\"personal data\\\"]\"}|type of value: ARRAY",
            "{\"key\": \"x\", \"value\": [{\"action\": \"personal data\"}]}|fields in value: [action]",
            "{\"key\": \"{}\", \"value\": \"{\\\"action\\\": \\\"personal data\\\"}\"}|fields in value: [action]"})
    void anUnclearAnswerIsNotCalledSuccessAndSaysWhatWasReceived(String answer, String hint) throws Exception {
        expectOnDemandAnswer(answer);

        runOnDemand("{\"userObjectId\": \"" + USER_ID + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("Unknown"))
                .andExpect(jsonPath("$.description").value(allOf(
                        containsString(hint), not(containsString("personal data")))));
    }

    @Test
    void alsoReadsAnAnswerWithPlainJsonInsteadOfTexts() throws Exception {
        expectOnDemandAnswer("""
                {"key": {"result": "Success", "details": {}}, "value": {"provisioningSteps": [{"name": "Export"}]}}""");

        runOnDemand("{\"userObjectId\": \"" + USER_ID + "\"}")
                .andExpect(jsonPath("$.status").value("Success"))
                .andExpect(jsonPath("$.steps[0].name").value("Export"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"userObjectId\": \" \"}", "{\"userObjectId\": \"adrian-test-user\"}",
            "{\"userObjectId\": \"" + USER_ID + "/x\"}"})
    void anInvalidUserIdIsRefusedBeforeAnyCall(String body) throws Exception {
        runOnDemand(body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_user_id"));
    }

    @Test
    void onDemandNeedsAJob() throws Exception {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found());

        runOnDemand("{\"userObjectId\": \"" + USER_ID + "\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("job_missing"));
    }

    @Test
    void bothEndpointsRequireSignIn() throws Exception {
        for (String step : List.of("provisioning-job", "provision-on-demand")) {
            mvc.perform(post("/api/entra/steps/" + step).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error").value("NotSignedIn"))
                    .andExpect(jsonPath("$.message").value(not(containsString("token"))));
        }
    }

    // ---- helpers ----

    private void expectExistingApp() {
        expectCall(HttpMethod.GET, SEARCH_SPS, found(OUR_SP));
        expectCall(HttpMethod.GET, "/applications(appId='app-id-1')?$select=id,appId,displayName",
                json(object("app-1", "app-id-1", "adrian-scim-app")));
    }

    private void expectOnDemandAnswer(String answer) {
        expectExistingApp();
        expectCall(HttpMethod.GET, JOBS, found(job("Active", "Active")));
        expectCall(HttpMethod.GET, JOB + "/schema", json(schema(false, true)));
        expectCall(HttpMethod.POST, JOB + "/provisionOnDemand", json(answer));
    }

    private void expectSecrets(ResponseCreator response) {
        expectToken(HttpMethod.PUT, SYNC + "/secrets", "value", """
                {"value": [{"key": "BaseAddress", "value": "https://scim.invalid/scim/v2"},
                           {"key": "SecretToken", "value": "%s"},
                           {"key": "SyncAll", "value": "false"}]}""", response);
    }

    private void expectConnectionTest(ResponseCreator response) {
        expectToken(HttpMethod.POST, JOB + "/validateCredentials", "credentials", """
                {"credentials": [{"key": "BaseAddress", "value": "https://scim.invalid/scim/v2"},
                                 {"key": "SecretToken", "value": "%s"}]}""", response);
    }

    /** The token is random, so the first request tells us what it is. Later ones must send the same. */
    private void expectToken(HttpMethod method, String path, String list, String body, ResponseCreator response) {
        microsoft.expect(requestTo("https://graph.invalid/v1.0" + path))
                .andExpect(method(method))
                .andExpect(request -> {
                    if (sentToken == null) {
                        sentToken = JsonPath.<List<String>>read(((MockClientHttpRequest) request).getBodyAsString(),
                                "$." + list + "[?(@.key == 'SecretToken')].value").getFirst();
                    }
                    content().json(body.formatted(sentToken), JsonCompareMode.STRICT).match(request);
                })
                .andRespond(recorded(method + " " + path, response));
    }

    private void expectCall(HttpMethod method, String path, ResponseCreator response) {
        expect(method, path, recorded(method + " " + path, response));
    }

    /** STRICT: no missing or extra fields. */
    private void expectCall(HttpMethod method, String path, String body, ResponseCreator response) {
        microsoft.expect(requestTo("https://graph.invalid/v1.0" + path))
                .andExpect(method(method))
                .andExpect(content().json(body, JsonCompareMode.STRICT))
                .andRespond(recorded(method + " " + path, response));
    }

    private ResponseCreator recorded(String call, ResponseCreator response) {
        return request -> {
            calls.add(call);
            return response.createResponse(request);
        };
    }

    private ResultActions runJobStep() throws Exception {
        return mvc.perform(post("/api/entra/steps/provisioning-job").session(MockMicrosoft.signedInSession()));
    }

    private ResultActions runOnDemand(String body) throws Exception {
        return mvc.perform(post("/api/entra/steps/provision-on-demand").session(MockMicrosoft.signedInSession())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String job(String state, String code) {
        return """
                {"id": "scim.job-1", "templateId": "scim", "schedule": {"interval": "PT40M", "state": "%s"},
                 "status": {"code": "%s"}}""".formatted(state, code);
    }

    private static String schema(boolean groupsEnabled, boolean usersEnabled) {
        return SCHEMA.replace("{0}", "" + groupsEnabled).replace("{1}", "" + usersEnabled);
    }

    private static ResponseCreator created(String body) {
        return withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
