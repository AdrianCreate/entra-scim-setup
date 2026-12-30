package com.adrian.entrascimsetup.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.adrian.entrascimsetup.MockMicrosoft;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.ResultActions;

@ExtendWith(OutputCaptureExtension.class)
class SetupRunTest extends SetupRunTestBase {

    private static final String READ_APP = "/applications(appId='app-id-1')?$select=id,appId,displayName";
    private static final String TEMPLATE = "/applicationTemplates/template-1";
    private static final String READ_SP = "/servicePrincipals/sp-1?$select=id,appId,displayName,appRoles";
    private static final String READ_GROUP = "/groups/group-1?$select=id,displayName,groupTypes,membershipRule";
    private static final String ASSIGNMENTS = "/servicePrincipals/sp-1/appRoleAssignedTo";
    private static final String SYNC = "/servicePrincipals/sp-1/synchronization";
    private static final String JOBS = SYNC + "/jobs";
    private static final String JOB = JOBS + "/scim.job-1";

    private static final String OUR_APP = object("app-1", "app-id-1", "adrian-scim-app");
    private static final String OUR_GROUP = """
            {"id": "group-1", "displayName": "adrian-scim-group", "groupTypes": ["DynamicMembership"],
             "membershipRule": "(user.userPrincipalName -startsWith \\"adrian-\\") -and \
            (user.userPrincipalName -endsWith \\"@example.com\\")"}""";
    private static final String OUR_ASSIGNMENT = """
            {"id": "assignment-1", "principalId": "group-1", "resourceId": "sp-1", "appRoleId": "role-a"}""";
    private static final String SCHEMA = """
            {"id": "schema-1", "synchronizationRules": [{"id": "rule-users", "name": "USER", "objectMappings": [
              {"enabled": true, "sourceObjectName": "User",
               "targetObjectName": "urn:ietf:params:scim:schemas:core:2.0:User",
               "attributeMappings": [{"targetAttributeName": "userName"}]}]}]}""";

    @Autowired
    private ExecutorService setupExecutor;

    private final List<String> tokensSentToEntra = new ArrayList<>();
    /** The step statuses whenever Graph was called. */
    private final List<String> progress = new ArrayList<>();

    // ---- success ----

    @Test
    void setsUpEverythingStepByStepAndShowsTheTokenOnlyOnce(CapturedOutput output) throws Exception {
        expectNewApp();
        expectNewGroup();
        expectNewJob(withNoContent());

        ResultActions start = postAsAdmin(RUN)
                .andExpect(status().isAccepted())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.run.overallStatus").value("RUNNING"))
                .andExpect(jsonPath("$.run.steps", hasSize(4)))
                .andExpect(jsonPath("$.run.steps[*].status", everyItem(is("PENDING"))))
                .andExpect(jsonPath("$.tokenDisplayWarning").value(containsString("Shown once only")));
        String runId = read(start, "$.runId");
        String token = read(start, "$.oneTimeScimSecretToken");

        assertThat(tokensSentToEntra).as("tested and then saved").containsExactly(token, token);
        assertThat(tokens.isValid(token)).isTrue();
        assertThat(progress.stream().distinct()).containsExactly(
                "SUCCEEDED RUNNING PENDING PENDING",
                "SUCCEEDED SUCCEEDED RUNNING PENDING",
                "SUCCEEDED SUCCEEDED SUCCEEDED RUNNING");

        String body = getAsAdmin("/api/entra/setup/runs/" + runId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overallStatus").value("SUCCEEDED"))
                .andExpect(jsonPath("$.canResume").value(false))
                .andExpect(jsonPath("$.finishedAt").isNotEmpty())
                .andExpect(jsonPath("$.steps[*].status", everyItem(is("SUCCEEDED"))))
                .andExpect(jsonPath("$.steps[0].reused").isEmpty())
                .andExpect(jsonPath("$.steps[1].reused").value(false))
                .andExpect(jsonPath("$.steps[1].attempts").value(2))
                .andExpect(jsonPath("$.steps[3].reused").value(false))
                .andExpect(jsonPath("$.resources.applicationObjectId").value("app-1"))
                .andExpect(jsonPath("$.resources.groupType").value("DYNAMIC"))
                .andExpect(jsonPath("$.resources.selectedRoleName").value("User"))
                .andExpect(jsonPath("$.resources.jobId").value("scim.job-1"))
                .andExpect(jsonPath("$.resources.jobRunning").value(true))
                .andExpect(jsonPath("$.manualFallback").isEmpty())
                .andReturn().getResponse().getContentAsString();
        String latest = getAsAdmin(LATEST).andReturn().getResponse().getContentAsString();
        assertThat(latest).isEqualTo(body);
        for (String text : List.of(body, orchestrator.getRun(runId).toString(), output.getAll())) {
            assertThat(text).doesNotContain(token).doesNotContain("fake-access-token");
        }
        assertThat(new SetupStartResponse(runId, null, token, "").toString()).doesNotContain(token);
        assertThat(new FallbackTokenResponse("", token, "", null).toString()).doesNotContain(token);
    }

    @Test
    void worksOnTheRealBackgroundThreadWithTheAdminsSignIn() throws Exception {
        background.target = setupExecutor;
        List<String> threads = new ArrayList<>();
        microsoft.expect(requestTo("https://graph.invalid/v1.0" + SEARCH_SPS))
                .andExpect(header("Authorization", "Bearer fake-access-token"))
                .andExpect(request -> threads.add(Thread.currentThread().getName()))
                .andRespond(found(OUR_SP));
        expectStep(HttpMethod.GET, READ_APP, json(OUR_APP));
        expectExistingGroup();
        expectExistingJob("Active");

        String runId = read(postAsAdmin(RUN).andExpect(status().isAccepted()), "$.runId");
        setupExecutor.submit(() -> { }).get(10, TimeUnit.SECONDS); // same single thread, so the run is over now

        assertThat(threads).containsExactly("scim-setup");
        getAsAdmin("/api/entra/setup/runs/" + runId)
                .andExpect(jsonPath("$.overallStatus").value("SUCCEEDED"))
                .andExpect(jsonPath("$.steps[3].summary").value(containsString("already running")));
    }

    // ---- failures ----

    @Test
    void aFailedConnectionTestIsAPartialFailureAndCanBeResumedWithoutDuplicates() throws Exception {
        expectNewApp();
        expectNewGroup();
        expectNewJobWithFailedConnectionTest();

        String token = read(postAsAdmin(RUN), "$.oneTimeScimSecretToken");

        ResultActions failed = getAsAdmin(LATEST)
                .andExpect(jsonPath("$.overallStatus").value("PARTIAL_FAILURE"))
                .andExpect(jsonPath("$.canResume").value(true))
                .andExpect(jsonPath("$.steps[2].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.steps[3].status").value("FAILED"))
                .andExpect(jsonPath("$.steps[3].diagnostic.httpStatus").value(400))
                .andExpect(jsonPath("$.steps[3].diagnostic.errorCode").value("scim_connection_failed"))
                .andExpect(jsonPath("$.steps[3].diagnostic.graphErrorCode").value("InvalidCredentials"))
                .andExpect(jsonPath("$.steps[3].diagnostic.requestId").value("req-1"))
                .andExpect(jsonPath("$.steps[3].diagnostic.retryable").value(false))
                .andExpect(jsonPath("$.resources.appDisplayName").value("adrian-scim-app"))
                .andExpect(jsonPath("$.resources.servicePrincipalId").value("sp-1"))
                .andExpect(jsonPath("$.resources.groupDisplayName").value("adrian-scim-group"))
                .andExpect(jsonPath("$.resources.jobId").value("scim.job-1"))
                .andExpect(jsonPath("$.resources.jobRunning").value(false))
                .andExpect(jsonPath("$.manualFallback.scimEndpointUrl").value("https://scim.invalid/scim/v2"))
                .andExpect(jsonPath("$.manualFallback.tokenFingerprint")
                        .value(tokens.getTokenMetadata().fingerprint()))
                .andExpect(jsonPath("$.manualFallback.alreadyCompletedSteps", hasSize(2)))
                .andExpect(jsonPath("$.manualFallback.remainingManualSteps[0]")
                        .value(containsString("Open 'adrian-scim-app' -> Provisioning")));
        assertThat(failed.andReturn().getResponse().getContentAsString()).doesNotContain(token);

        // Second click: any create of an app, group or job would be an unexpected request and fail the test.
        microsoft.verify();
        microsoft.reset();
        expectExistingApp();
        expectExistingGroup();
        expectExistingJob("Disabled");
        expectStep(HttpMethod.POST, JOB + "/start", withNoContent());

        String newToken = read(postAsAdmin(RUN).andExpect(status().isAccepted()), "$.oneTimeScimSecretToken");

        assertThat(newToken).isNotEqualTo(token);
        assertThat(tokensSentToEntra).endsWith(newToken, newToken);
        getAsAdmin(LATEST)
                .andExpect(jsonPath("$.overallStatus").value("SUCCEEDED"))
                .andExpect(jsonPath("$.steps[1].reused").value(true))
                .andExpect(jsonPath("$.steps[2].reused").value(true))
                .andExpect(jsonPath("$.steps[3].reused").value(true));
    }

    @Test
    void aMissingPermissionStopsAtTheAppAndExplainsTheWholeManualSetup() throws Exception {
        expectStep(HttpMethod.GET, SEARCH_SPS, found());
        expectStep(HttpMethod.GET, TEMPLATE, template());
        expectStep(HttpMethod.POST, TEMPLATE + "/instantiate", error(403, "Authorization_RequestDenied"));

        postAsAdmin(RUN).andExpect(status().isAccepted());

        getAsAdmin(LATEST)
                .andExpect(jsonPath("$.overallStatus").value("FAILED"))
                .andExpect(jsonPath("$.canResume").value(true))
                .andExpect(jsonPath("$.steps[1].status").value("FAILED"))
                .andExpect(jsonPath("$.steps[1].attempts").value(1))
                .andExpect(jsonPath("$.steps[1].diagnostic.category").value("PERMANENT_PERMISSION"))
                .andExpect(jsonPath("$.steps[1].diagnostic.httpStatus").value(403))
                .andExpect(jsonPath("$.steps[1].diagnostic.graphErrorCode").value("Authorization_RequestDenied"))
                .andExpect(jsonPath("$.steps[1].diagnostic.operation").value("create app"))
                .andExpect(jsonPath("$.steps[2].status").value("SKIPPED"))
                .andExpect(jsonPath("$.steps[3].status").value("SKIPPED"))
                .andExpect(jsonPath("$.resources.servicePrincipalId").isEmpty())
                .andExpect(jsonPath("$.manualFallback.scimEndpointUrl").value("https://scim.invalid/scim/v2"))
                .andExpect(jsonPath("$.manualFallback.alreadyCompletedSteps", hasSize(0)))
                .andExpect(jsonPath("$.manualFallback.remainingManualSteps", hasSize(7)))
                .andExpect(jsonPath("$.manualFallback.remainingManualSteps[0]")
                        .value(containsString("Create your own application")))
                .andExpect(jsonPath("$.manualFallback.remainingManualSteps[5]")
                        .value(containsString("Scope settings -> Groups")));
    }

    @Test
    void anAppThatExistsButNeverBecomesReadableIsStillReported() throws Exception {
        expectStep(HttpMethod.GET, SEARCH_SPS, found());
        expectStep(HttpMethod.GET, TEMPLATE, template());
        expectStep(HttpMethod.POST, TEMPLATE + "/instantiate", createdApp());
        for (int i = 0; i < 8; i++) {
            expectStep(HttpMethod.GET, READ_SP, error(401, "UnknownError"));
        }

        postAsAdmin(RUN);

        getAsAdmin(LATEST)
                .andExpect(jsonPath("$.overallStatus").value("PARTIAL_FAILURE"))
                .andExpect(jsonPath("$.steps[1].status").value("FAILED"))
                .andExpect(jsonPath("$.steps[1].attempts").value(8))
                .andExpect(jsonPath("$.steps[1].diagnostic.retryable").value(true))
                .andExpect(jsonPath("$.resources.servicePrincipalId").value("sp-1"));
    }

    /** Seen live: the app was readable, but the provisioning service did not know it yet. */
    @Test
    void waitsUntilTheProvisioningServiceKnowsTheNewApp() throws Exception {
        expectNewApp();
        expectNewGroup();
        for (int i = 0; i < 7; i++) {
            expectStep(HttpMethod.GET, JOBS, unexplained401());
        }
        expectNewJob(withNoContent());

        postAsAdmin(RUN);

        getAsAdmin(LATEST).andExpect(jsonPath("$.overallStatus").value("SUCCEEDED"));
    }

    @Test
    void aFailureWithoutAnExplanationStillSaysSomethingUseful() throws Exception {
        expectExistingApp();
        expectExistingGroup();
        for (int i = 0; i < 8; i++) {
            expectStep(HttpMethod.GET, JOBS, unexplained401());
        }

        postAsAdmin(RUN);

        getAsAdmin(LATEST)
                .andExpect(jsonPath("$.overallStatus").value("PARTIAL_FAILURE"))
                .andExpect(jsonPath("$.steps[3].diagnostic.operation").value("find provisioning job"))
                .andExpect(jsonPath("$.steps[3].diagnostic.message").value(containsString("no explanation")))
                .andExpect(jsonPath("$.steps[3].diagnostic.message").value(containsString("run the setup again")));
    }

    @Test
    void aGroupThatCannotBeAssignedIsReportedAndNotCreatedAgainByHand() throws Exception {
        expectExistingApp();
        expectStep(HttpMethod.GET, SEARCH_GROUPS, found(OUR_GROUP));
        expectStep(HttpMethod.GET, ASSIGNMENTS, found());
        expectStep(HttpMethod.POST, ASSIGNMENTS, error(403, "Authorization_RequestDenied"));

        postAsAdmin(RUN);

        getAsAdmin(LATEST)
                .andExpect(jsonPath("$.overallStatus").value("PARTIAL_FAILURE"))
                .andExpect(jsonPath("$.resources.groupId").value("group-1"))
                .andExpect(jsonPath("$.resources.selectedRoleName").isEmpty())
                .andExpect(jsonPath("$.manualFallback.alreadyCompletedSteps", hasSize(1)))
                .andExpect(jsonPath("$.manualFallback.remainingManualSteps", hasSize(5)))
                .andExpect(jsonPath("$.manualFallback.remainingManualSteps[0]")
                        .value(containsString("Users and groups")));
    }

    // ---- one at a time ----

    @Test
    void whileARunIsActiveNothingElseMayInterfere() throws Exception {
        List<Runnable> queue = new ArrayList<>();
        background.target = queue::add;
        String token = read(postAsAdmin(RUN).andExpect(status().isAccepted()), "$.oneTimeScimSecretToken");

        for (ResultActions refused : List.of(postAsAdmin(RUN), postAsAdmin(FALLBACK),
                postAsAdmin("/api/entra/steps/app"), postAsAdmin("/api/entra/steps/group-assignment"),
                postAsAdmin("/api/entra/steps/provisioning-job"), postAsAdmin("/api/scim/token/generate"),
                mvc.perform(delete("/api/entra/cleanup").session(MockMicrosoft.signedInSession())))) {
            refused.andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("setup_in_progress"));
        }
        assertThat(queue).hasSize(1);
        assertThat(tokens.isValid(token)).as("the second click did not end the first run's token").isTrue();

        expectExistingApp();
        expectExistingGroup();
        expectExistingJob("Active");
        queue.getFirst().run(); // outside any web request, like on a real background thread

        getAsAdmin(LATEST).andExpect(jsonPath("$.overallStatus").value("SUCCEEDED"));
        postAsAdmin(FALLBACK).andExpect(status().isOk());
    }

    @Test
    void aSingleStepBlocksARunOnlyUntilItIsOver() throws Exception {
        expect(HttpMethod.GET, SEARCH_SPS, request -> {
            try {
                postAsAdmin(RUN).andExpect(status().isConflict());
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            return error(403, "Authorization_RequestDenied").createResponse(request);
        });
        postAsAdmin("/api/entra/steps/app").andExpect(status().isBadGateway());

        microsoft.verify();
        microsoft.reset();
        expectExistingApp();
        expectExistingGroup();
        expectExistingJob("Active");
        postAsAdmin(RUN).andExpect(status().isAccepted());
        getAsAdmin(LATEST).andExpect(jsonPath("$.overallStatus").value("SUCCEEDED"));
    }

    /** The admin's browser would send the session cookie along, so a sign-in alone must not be enough. */
    @Test
    void aRequestFromAnotherPageChangesNothingAlthoughTheAdminIsSignedIn() throws Exception {
        String token = tokens.generateAndActivate().token();

        for (String path : List.of(RUN, FALLBACK, "/api/scim/token/generate")) {
            mvc.perform(post(path).session(MockMicrosoft.signedInSession()).header("X-Requested-With", ""))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("not_from_our_page"));
        }

        assertThat(tokens.isValid(token)).isTrue();
    }

    @Test
    void aTokenReplacedBeforeTheRunBeginsStopsTheRun() throws Exception {
        List<Runnable> queue = new ArrayList<>();
        background.target = queue::add;
        postAsAdmin(RUN);
        tokens.generateAndActivate();

        queue.getFirst().run();

        getAsAdmin(LATEST)
                .andExpect(jsonPath("$.overallStatus").value("FAILED"))
                .andExpect(jsonPath("$.steps[0].diagnostic.errorCode").value("scim_token_replaced"));
    }

    @Test
    void aRunThatCannotBeStartedLeavesNothingBehind() throws Exception {
        String before = getAsAdmin(LATEST).andReturn().getResponse().getContentAsString();
        background.target = task -> {
            throw new RejectedExecutionException("shutting down");
        };

        assertThatThrownBy(() -> postAsAdmin(RUN)).hasRootCauseInstanceOf(RejectedExecutionException.class);

        assertThat(getAsAdmin(LATEST).andReturn().getResponse().getContentAsString()).isEqualTo(before);
        postAsAdmin(FALLBACK).andExpect(status().isOk()); // not blocked
    }

    // ---- fallback token and lookups ----

    @Test
    void theFallbackTokenReplacesTheOldOneAndEntraMustBeToldAboutIt(CapturedOutput output) throws Exception {
        expectExistingApp();
        expectExistingGroup();
        expectExistingJob("Active");
        String oldToken = read(postAsAdmin(RUN), "$.oneTimeScimSecretToken");

        ResultActions response = postAsAdmin(FALLBACK)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.scimEndpointUrl").value("https://scim.invalid/scim/v2"))
                .andExpect(jsonPath("$.tokenDisplayWarning").value(containsString("previous token no longer works")))
                .andExpect(jsonPath("$.manualFallback.remainingManualSteps[0]")
                        .value(containsString("Provisioning -> Connectivity")));
        String newToken = read(response, "$.oneTimeScimSecretToken");

        assertThat(tokens.isValid(newToken)).isTrue();
        assertThat(tokens.isValid(oldToken)).isFalse();
        assertThat(output).doesNotContain(newToken);
        String latest = getAsAdmin(LATEST)
                .andExpect(jsonPath("$.manualFallback.tokenFingerprint")
                        .value(tokens.getTokenMetadata().fingerprint()))
                .andReturn().getResponse().getContentAsString();
        assertThat(latest).doesNotContain(newToken);
    }

    @Test
    void afterACleanupTheLatestRunIsForgottenAndTheFallbackStartsFromScratch() throws Exception {
        expect(HttpMethod.GET, "/applications?$filter=displayName%20eq%20'adrian-scim-app'"
                + "&$select=id,appId,displayName", found());
        expect(HttpMethod.GET, SEARCH_SPS, found());
        expect(HttpMethod.GET, SEARCH_GROUPS, found());
        mvc.perform(delete("/api/entra/cleanup").session(MockMicrosoft.signedInSession())).andExpect(status().isOk());

        getAsAdmin(LATEST)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runId").isEmpty())
                .andExpect(jsonPath("$.overallStatus").isEmpty())
                .andExpect(jsonPath("$.steps", hasSize(4)));
        postAsAdmin(FALLBACK)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.manualFallback.remainingManualSteps", hasSize(7)));
    }

    @Test
    void onlyTheMostRecentRunsAreKept() throws Exception {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i <= ScimSetupOrchestrator.MAX_RUNS; i++) {
            expectStep(HttpMethod.GET, SEARCH_SPS, error(403, "Authorization_RequestDenied"));
            ids.add(read(postAsAdmin(RUN), "$.runId"));
            microsoft.verify();
            microsoft.reset();
        }

        getAsAdmin("/api/entra/setup/runs/" + ids.getFirst())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("unknown_run"));
        getAsAdmin("/api/entra/setup/runs/" + ids.getLast()).andExpect(status().isOk());
    }

    @Test
    void withoutASignInNothingWorksAndTheTokenStays() throws Exception {
        String token = tokens.generateAndActivate().token();

        for (ResultActions response : List.of(mvc.perform(post(RUN)), mvc.perform(post(FALLBACK)),
                mvc.perform(get(LATEST)), mvc.perform(get("/api/entra/setup/runs/some-id")))) {
            response.andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error").value("NotSignedIn"))
                    .andExpect(jsonPath("$.message").value(not(containsString("token"))));
        }

        assertThat(tokens.isValid(token)).isTrue();
    }

    // ---- Microsoft's side ----

    private void expectNewApp() {
        expectStep(HttpMethod.GET, SEARCH_SPS, found());
        expectStep(HttpMethod.GET, TEMPLATE, template());
        expectStep(HttpMethod.POST, TEMPLATE + "/instantiate", createdApp());
        expectStep(HttpMethod.GET, READ_SP, error(404, "Request_ResourceNotFound"));
        expectStep(HttpMethod.GET, READ_SP, json(OUR_SP));
        expectStep(HttpMethod.GET, SEARCH_SPS, found(OUR_SP));
    }

    private void expectExistingApp() {
        expectStep(HttpMethod.GET, SEARCH_SPS, found(OUR_SP));
        expectStep(HttpMethod.GET, READ_APP, json(OUR_APP));
    }

    private void expectNewGroup() {
        expectStep(HttpMethod.GET, SEARCH_GROUPS, found());
        expectStep(HttpMethod.POST, "/groups", created(OUR_GROUP));
        expectStep(HttpMethod.GET, READ_GROUP, json(OUR_GROUP));
        expectStep(HttpMethod.GET, SEARCH_GROUPS, found(OUR_GROUP));
        expectStep(HttpMethod.GET, ASSIGNMENTS, found());
        expectStep(HttpMethod.POST, ASSIGNMENTS, created(OUR_ASSIGNMENT));
    }

    private void expectExistingGroup() {
        expectStep(HttpMethod.GET, SEARCH_GROUPS, found(OUR_GROUP));
        expectStep(HttpMethod.GET, ASSIGNMENTS, found(OUR_ASSIGNMENT));
    }

    private void expectNewJob(ResponseCreator connectionTest) {
        expectStep(HttpMethod.GET, JOBS, found());
        expectStep(HttpMethod.POST, JOBS, created(job("Disabled")));
        expectStep(HttpMethod.GET, JOB, json(job("Disabled")));
        expectStep(HttpMethod.GET, JOBS, found(job("Disabled")));
        expectToken(HttpMethod.POST, JOB + "/validateCredentials", connectionTest);
        expectToken(HttpMethod.PUT, SYNC + "/secrets", withNoContent());
        expectStep(HttpMethod.GET, JOB + "/schema", json(SCHEMA));
        expectStep(HttpMethod.POST, JOB + "/start", withNoContent());
    }

    private void expectNewJobWithFailedConnectionTest() {
        expectStep(HttpMethod.GET, JOBS, found());
        expectStep(HttpMethod.POST, JOBS, created(job("Disabled")));
        expectStep(HttpMethod.GET, JOB, json(job("Disabled")));
        expectStep(HttpMethod.GET, JOBS, found(job("Disabled")));
        expectToken(HttpMethod.POST, JOB + "/validateCredentials", error(400, "InvalidCredentials"));
    }

    private void expectExistingJob(String state) {
        expectStep(HttpMethod.GET, JOBS, found(job(state)));
        expectToken(HttpMethod.POST, JOB + "/validateCredentials", withNoContent());
        expectToken(HttpMethod.PUT, SYNC + "/secrets", withNoContent());
        expectStep(HttpMethod.GET, JOB + "/schema", json(SCHEMA));
    }

    private void expectStep(HttpMethod method, String path, ResponseCreator response) {
        expect(method, path, request -> {
            recordProgress();
            return response.createResponse(request);
        });
    }

    private void expectToken(HttpMethod method, String path, ResponseCreator response) {
        microsoft.expect(requestTo("https://graph.invalid/v1.0" + path))
                .andExpect(method(method))
                .andExpect(request -> tokensSentToEntra.addAll(JsonPath.<List<String>>read(
                        ((MockClientHttpRequest) request).getBodyAsString(), "$..[?(@.key == 'SecretToken')].value")))
                .andRespond(request -> {
                    recordProgress();
                    return response.createResponse(request);
                });
    }

    private void recordProgress() {
        progress.add(String.join(" ", orchestrator.getLatest().steps().stream()
                .map(step -> step.status().name()).toList()));
    }

    private static ResponseCreator unexplained401() {
        return withStatus(HttpStatus.UNAUTHORIZED).body("{\"error\": {\"code\": \"UnknownError\", \"message\": \"\"}}");
    }

    private static ResponseCreator created(String body) {
        return withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private static ResponseCreator createdApp() {
        return created("{\"application\": " + OUR_APP + ", \"servicePrincipal\": " + OUR_SP + "}");
    }

    private static ResponseCreator template() {
        return json("{\"id\": \"template-1\", \"displayName\": \"Custom\", \"supportedProvisioningTypes\": [\"sync\"]}");
    }

    private static String job(String state) {
        return """
                {"id": "scim.job-1", "templateId": "scim", "schedule": {"state": "%s"}, "status": {"code": "x"}}"""
                .formatted(state);
    }
}
