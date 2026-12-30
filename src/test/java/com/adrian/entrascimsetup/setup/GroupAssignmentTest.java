package com.adrian.entrascimsetup.setup;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.adrian.entrascimsetup.MockMicrosoft;
import java.net.SocketTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.ResultActions;

class GroupAssignmentTest extends SetupEndpointTestBase {

    private static final String READ_GROUP = "/groups/group-1?$select=id,displayName,groupTypes,membershipRule";
    private static final String ASSIGNMENTS = "/servicePrincipals/sp-1/appRoleAssignedTo";

    private static final String RULE = "(user.userPrincipalName -startsWith \\\"adrian-\\\")"
            + " -and (user.userPrincipalName -endsWith \\\"@example.com\\\")";
    private static final String DYNAMIC_GROUP = group("adrian-scim-group", "\"DynamicMembership\"", RULE);
    private static final String STATIC_GROUP = """
            {"id": "group-1", "displayName": "adrian-scim-group", "groupTypes": [], "membershipRule": null}""";
    private static final String OUR_ASSIGNMENT = """
            {"id": "assignment-1", "principalId": "group-1", "resourceId": "sp-1", "appRoleId": "role-a"}""";
    private static final String OTHER_ASSIGNMENT = """
            {"id": "assignment-9", "principalId": "someone-else", "resourceId": "sp-1", "appRoleId": "role-a"}""";

    private static final String CREATE_DYNAMIC = """
            {"displayName": "adrian-scim-group", "mailEnabled": false, "mailNickname": "adrian-scim-group",
             "securityEnabled": true, "groupTypes": ["DynamicMembership"], "membershipRule": "%s",
             "membershipRuleProcessingState": "On"}""".formatted(RULE);
    private static final String CREATE_STATIC = """
            {"displayName": "adrian-scim-group", "mailEnabled": false, "mailNickname": "adrian-scim-group",
             "securityEnabled": true, "groupTypes": []}""";

    @Test
    void createsADynamicGroupAndAssignsItToTheApp() throws Exception {
        expectExistingApp();
        expect(HttpMethod.GET, SEARCH_GROUPS, found());
        expectPost("/groups", CREATE_DYNAMIC, created(DYNAMIC_GROUP));
        expect(HttpMethod.GET, READ_GROUP, error(404, "Request_ResourceNotFound"));
        expect(HttpMethod.GET, READ_GROUP, json(DYNAMIC_GROUP));
        expect(HttpMethod.GET, SEARCH_GROUPS, found(DYNAMIC_GROUP));
        expect(HttpMethod.GET, ASSIGNMENTS, found(OTHER_ASSIGNMENT));
        expectAssignment(created(OUR_ASSIGNMENT));

        runGroupStep()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupId").value("group-1"))
                .andExpect(jsonPath("$.groupDisplayName").value("adrian-scim-group"))
                .andExpect(jsonPath("$.groupCreated").value(true))
                .andExpect(jsonPath("$.groupType").value("DYNAMIC"))
                .andExpect(jsonPath("$.dynamicMembershipFallback").value(false))
                .andExpect(jsonPath("$.warning").isEmpty())
                .andExpect(jsonPath("$.groupReadinessAttempts").value(2))
                .andExpect(jsonPath("$.selectedRole.appRoleId").value("role-a"))
                .andExpect(jsonPath("$.selectedRole.displayName").value("User"))
                .andExpect(jsonPath("$.assignmentId").value("assignment-1"))
                .andExpect(jsonPath("$.assignmentCreated").value(true));
    }

    @Test
    void aSecondRunChangesNothing() throws Exception {
        expectExistingApp();
        expect(HttpMethod.GET, SEARCH_GROUPS, found(DYNAMIC_GROUP));
        expect(HttpMethod.GET, ASSIGNMENTS, found(OTHER_ASSIGNMENT, OUR_ASSIGNMENT));

        runGroupStep()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupCreated").value(false))
                .andExpect(jsonPath("$.warning").isEmpty())
                .andExpect(jsonPath("$.assignmentId").value("assignment-1"))
                .andExpect(jsonPath("$.assignmentCreated").value(false));
    }

    @ParameterizedTest
    @CsvSource({"400, Request_BadRequest", "403, Authentication_RequestFromNonPremiumTenantOrB2CTenant"})
    void withoutALicenseAnOrdinaryGroupIsUsed(int status, String code) throws Exception {
        expectExistingApp();
        expect(HttpMethod.GET, SEARCH_GROUPS, found());
        expectPost("/groups", CREATE_DYNAMIC, error(status, code));
        expectPost("/groups", CREATE_STATIC, created(STATIC_GROUP));
        expect(HttpMethod.GET, READ_GROUP, json(STATIC_GROUP));
        expect(HttpMethod.GET, SEARCH_GROUPS, found(STATIC_GROUP));
        expect(HttpMethod.GET, ASSIGNMENTS, found());
        expectAssignment(created(OUR_ASSIGNMENT));

        runGroupStep()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupType").value("ASSIGNED"))
                .andExpect(jsonPath("$.dynamicMembershipFallback").value(true))
                .andExpect(jsonPath("$.warning").value(allOf(
                        containsString("add its members by hand"), containsString("some message"))))
                .andExpect(jsonPath("$.assignmentCreated").value(true));
    }

    @Test
    void missingPermissionDoesNotFallBack() throws Exception {
        expectExistingApp();
        expect(HttpMethod.GET, SEARCH_GROUPS, found());
        expectPost("/groups", CREATE_DYNAMIC, error(403, "Authorization_RequestDenied"));

        runGroupStep()
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("Authorization_RequestDenied"))
                .andExpect(jsonPath("$.operation").value("create group"))
                .andExpect(jsonPath("$.attempts", hasSize(1)));
    }

    @Test
    void aTimedOutGroupCreateIsNotRepeated() throws Exception {
        expectExistingApp();
        expect(HttpMethod.GET, SEARCH_GROUPS, found());
        expectPost("/groups", CREATE_DYNAMIC, withException(new SocketTimeoutException("timed out")));

        runGroupStep()
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("create_outcome_unknown"));
    }

    @Test
    void stopsWhenSeveralGroupsMatch() throws Exception {
        expectExistingApp();
        expect(HttpMethod.GET, SEARCH_GROUPS, found(DYNAMIC_GROUP, DYNAMIC_GROUP.replace("group-1", "group-2")));

        runGroupStep()
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("duplicate_groups"))
                .andExpect(jsonPath("$.message").value(allOf(containsString("group-1"), containsString("group-2"))));
    }

    @Test
    void someoneElsesGroupIsNeverUsed() throws Exception {
        expectExistingApp();
        expect(HttpMethod.GET, SEARCH_GROUPS, found(
                group("scim-group", "", ""), group("Adrian-Scim-Group", "", "")));
        // Trying to create our own proves that neither was picked.
        expectPost("/groups", CREATE_DYNAMIC, error(403, "Authorization_RequestDenied"));

        runGroupStep().andExpect(status().isBadGateway());
    }

    @Test
    void anExistingGroupWithAnotherRuleIsReportedButNotChanged() throws Exception {
        expectExistingApp();
        expect(HttpMethod.GET, SEARCH_GROUPS,
                found(group("adrian-scim-group", "\"DynamicMembership\"", "user.accountEnabled -eq true")));
        expect(HttpMethod.GET, ASSIGNMENTS, found(OUR_ASSIGNMENT));

        runGroupStep()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warning").value(containsString("user.accountEnabled -eq true")));
    }

    @Test
    void assignmentWaitsForTheNewGroupAndLooksAgainBeforeEveryAttempt() throws Exception {
        expectExistingApp();
        expect(HttpMethod.GET, SEARCH_GROUPS, found(DYNAMIC_GROUP));
        expect(HttpMethod.GET, ASSIGNMENTS, found());
        expectAssignment(error(404, "Request_ResourceNotFound")); // group not known here yet
        expect(HttpMethod.GET, ASSIGNMENTS, found());
        expectAssignment(withException(new SocketTimeoutException("timed out"))); // but it did work
        expect(HttpMethod.GET, ASSIGNMENTS, found(OUR_ASSIGNMENT));

        runGroupStep()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assignmentId").value("assignment-1"));
    }

    @Test
    void requiresSignIn() throws Exception {
        mvc.perform(post("/api/entra/steps/group-assignment")).andExpect(status().isUnauthorized());
    }

    @Test
    void cleanupDeletesAppAndGroup() throws Exception {
        expectCleanupSearch(DYNAMIC_GROUP);
        expect(HttpMethod.DELETE, "/applications/app-1", withNoContent());
        expect(HttpMethod.DELETE, "/servicePrincipals/sp-1", error(404, "Request_ResourceNotFound"));
        expect(HttpMethod.DELETE, "/groups/group-1", withNoContent());

        runCleanup()
                .andExpect(jsonPath("$.complete").value(true))
                .andExpect(jsonPath("$.items[0].outcome").value("DELETED"))
                .andExpect(jsonPath("$.items[1].outcome").value("ALREADY_GONE"))
                .andExpect(jsonPath("$.items[2].type").value("group"))
                .andExpect(jsonPath("$.items[2].outcome").value("DELETED"));
    }

    @Test
    void cleanupAcceptsThatTheGroupIsAlreadyGone() throws Exception {
        expect(HttpMethod.GET, SEARCH_APPS, found());
        expect(HttpMethod.GET, SEARCH_SPS, found());
        expect(HttpMethod.GET, SEARCH_GROUPS, found(STATIC_GROUP));
        expect(HttpMethod.DELETE, "/groups/group-1", error(404, "Request_ResourceNotFound"));

        runCleanup()
                .andExpect(jsonPath("$.complete").value(true))
                .andExpect(jsonPath("$.items[0].outcome").value("ALREADY_GONE"));
    }

    @Test
    void cleanupNeverDeletesSomeoneElsesGroup() throws Exception {
        expect(HttpMethod.GET, SEARCH_APPS, found());
        expect(HttpMethod.GET, SEARCH_SPS, found());
        expect(HttpMethod.GET, SEARCH_GROUPS, found(
                group("scim-group", "", ""), group("Adrian-scim-group", "", ""), group("adrian-other", "", "")));

        runCleanup()
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[?(@.outcome != 'SKIPPED')]", hasSize(0)));
    }

    private static final String SEARCH_APPS =
            "/applications?$filter=displayName%20eq%20'adrian-scim-app'&$select=id,appId,displayName";
    private static final String OUR_APP = object("app-1", "app-id-1", "adrian-scim-app");

    private void expectExistingApp() {
        expect(HttpMethod.GET, SEARCH_SPS, found(OUR_SP));
        expect(HttpMethod.GET, "/applications(appId='app-id-1')?$select=id,appId,displayName", json(OUR_APP));
    }

    private void expectCleanupSearch(String group) {
        expect(HttpMethod.GET, SEARCH_APPS, found(OUR_APP));
        expect(HttpMethod.GET, SEARCH_SPS, found(OUR_SP));
        expect(HttpMethod.GET, SEARCH_GROUPS, found(group));
    }

    private void expectAssignment(ResponseCreator response) {
        expectPost(ASSIGNMENTS, "{\"principalId\": \"group-1\", \"resourceId\": \"sp-1\", \"appRoleId\": \"role-a\"}",
                response);
    }

    /** STRICT: no missing or extra fields. */
    private void expectPost(String path, String body, ResponseCreator response) {
        microsoft.expect(requestTo("https://graph.invalid/v1.0" + path))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json(body, JsonCompareMode.STRICT))
                .andRespond(response);
    }

    private ResultActions runGroupStep() throws Exception {
        return mvc.perform(post("/api/entra/steps/group-assignment").session(MockMicrosoft.signedInSession()));
    }

    private ResultActions runCleanup() throws Exception {
        return mvc.perform(delete("/api/entra/cleanup").session(MockMicrosoft.signedInSession()))
                .andExpect(status().isOk());
    }

    private static ResponseCreator created(String body) {
        return withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private static String group(String displayName, String groupTypes, String rule) {
        return """
                {"id": "group-1", "displayName": "%s", "groupTypes": [%s], "membershipRule": "%s"}"""
                .formatted(displayName, groupTypes, rule);
    }
}
