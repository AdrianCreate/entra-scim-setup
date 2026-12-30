package com.adrian.entrascimsetup.scim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.adrian.entrascimsetup.MockMicrosoft;
import com.adrian.entrascimsetup.scim.ScimEvent.Operation;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {
        "app.resource-prefix=adrian-",
        "entra.tenant-id=test-tenant",
        "entra.client-id=test-client",
        "entra.client-secret=test-secret",
        "entra.redirect-uri=http://localhost:8080/auth/callback",
        "graph.base-url=https://graph.invalid/v1.0",
        "scim.public-base-url=https://scim.invalid",
        "scim.target-domain="
})
@AutoConfigureMockMvc
@Import(MockMicrosoft.class)
@ExtendWith(OutputCaptureExtension.class)
class ScimControllerTest {

    private static final String SCIM_JSON = "application/scim+json";

    /** What Entra sends by default, including attributes we do not store. */
    private static final String NEW_USER = """
            {"schemas": ["urn:ietf:params:scim:schemas:core:2.0:User",
                         "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User"],
             "externalId": "entra-1", "userName": "%s", "active": true, "displayName": "Adrian Test",
             "title": "Tester", "meta": {"resourceType": "User"},
             "name": {"formatted": "Adrian Test", "givenName": "Adrian", "familyName": "Test"},
             "emails": [{"type": "home", "value": "home@example.com"},
                        {"primary": true, "type": "work", "value": "work@example.com"}],
             "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User": {"department": "IT"}}""";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ScimTokenService tokens;
    @Autowired
    private ScimStore store;

    private String token;
    private String userName;

    @BeforeEach
    void newTokenAndNoUsers() {
        token = tokens.generateAndActivate().token();
        store.all().forEach(user -> store.delete(user.id()));
        userName = "adrian-" + UUID.randomUUID() + "@example.com";
    }

    // ---- token ----

    @ParameterizedTest
    @ValueSource(strings = {"", "Bearer", "Bearer ", "Bearer wrong-token-value", "Basic wrong-token-value"})
    void refusesRequestsWithoutTheRightToken(String header, CapturedOutput output) throws Exception {
        MockHttpServletRequestBuilder request = get("/scim/v2/Users");
        if (!header.isEmpty()) {
            request.header("Authorization", header);
        }

        mvc.perform(request)
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(SCIM_JSON))
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.schemas[0]").value("urn:ietf:params:scim:api:messages:2.0:Error"))
                .andExpect(jsonPath("$.status").value("401"))
                .andExpect(content().string(not(containsString("wrong-token-value"))));

        assertThat(lastEvent().operation()).isEqualTo(Operation.AUTH_FAILED);
        assertThat(lastEvent().httpStatus()).isEqualTo(401);
        assertThat(lastEvent().toString()).doesNotContain("wrong-token-value");
        assertThat(output).doesNotContain("wrong-token-value");
    }

    @Test
    void theRightTokenInAnotherSchemeIsRefused() throws Exception {
        mvc.perform(get("/scim/v2/Users").header("Authorization", "Basic " + token))
                .andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/scim/v2/Users/x", "/scim/v2/ServiceProviderConfig", "/scim/v2/Groups", "/scim/v2/anything/else"})
    void everyScimAddressNeedsTheToken(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
    }

    @Test
    void aRefusedCreateStoresNothing() throws Exception {
        mvc.perform(post("/scim/v2/Users").contentType(SCIM_JSON).content(NEW_USER.formatted(userName)))
                .andExpect(status().isUnauthorized());

        assertThat(store.all()).isEmpty();
    }

    @Test
    void theTokenNeverShowsUpInLogsOrEvents(CapturedOutput output) throws Exception {
        String id = createUser();
        send(get("/scim/v2/Users/" + id));

        assertThat(output).contains("SCIM CREATE").doesNotContain(token);
        assertThat(store.events().toString()).doesNotContain(token);
    }

    // ---- search and read ----

    @Test
    void entrasConnectionTestGetsAnEmptyList() throws Exception {
        search("userName eq \"nonexistent-guid\"")
                .andExpect(content().contentType(SCIM_JSON))
                .andExpect(jsonPath("$.schemas[0]").value("urn:ietf:params:scim:api:messages:2.0:ListResponse"))
                .andExpect(jsonPath("$.totalResults").value(0))
                .andExpect(jsonPath("$.startIndex").value(1))
                .andExpect(jsonPath("$.itemsPerPage").value(0))
                .andExpect(jsonPath("$.Resources").isArray())
                .andExpect(jsonPath("$.Resources", hasSize(0)));

        assertThat(lastEvent().operation()).isEqualTo(Operation.PROBE);
        assertThat(lastEvent().userName()).isEqualTo("nonexistent-guid");
    }

    @Test
    void createdUserCanBeFoundAndRead() throws Exception {
        String id = createUser();
        createUser("adrian-someone-else@example.com");

        search("userName eq \"" + userName.toUpperCase() + "\"")
                .andExpect(jsonPath("$.totalResults").value(1))
                .andExpect(jsonPath("$.Resources[0].id").value(id));
        search("externalid EQ \"entra-1\"").andExpect(jsonPath("$.totalResults").value(2));
        search("externalId eq \"ENTRA-1\"").andExpect(jsonPath("$.totalResults").value(0));
        send(get("/scim/v2/Users/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userName").value(userName));
    }

    @Test
    void searchHandlesQuotesInNames() throws Exception {
        createUser("o\\\"brien");

        search("userName eq \"o\\\"brien\"").andExpect(jsonPath("$.totalResults").value(1));
    }

    @Test
    void searchCanBePaged() throws Exception {
        for (int i = 0; i < 3; i++) {
            createUser("adrian-" + i);
        }

        send(get("/scim/v2/Users").param("startIndex", "3").param("count", "2"))
                .andExpect(jsonPath("$.totalResults").value(3))
                .andExpect(jsonPath("$.startIndex").value(3))
                .andExpect(jsonPath("$.itemsPerPage").value(1));
        send(get("/scim/v2/Users").param("startIndex", "x")).andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "userName", "displayName eq \"x\"", "userName sw \"x\"", "userName eq \"a\" or userName eq \"b\""})
    void unsupportedFiltersAreRefusedInsteadOfReturningEverybody(String filter) throws Exception {
        send(get("/scim/v2/Users").param("filter", filter))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.scimType").value("invalidFilter"));
    }

    @Test
    void unknownUserIsAScim404() throws Exception {
        for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[] {
                get("/scim/v2/Users/none"), delete("/scim/v2/Users/none"),
                put("/scim/v2/Users/none").contentType(SCIM_JSON).content(NEW_USER.formatted(userName)),
                patch("/scim/v2/Users/none").contentType(SCIM_JSON).content("{\"Operations\": []}")}) {
            send(request)
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentType(SCIM_JSON))
                    .andExpect(jsonPath("$.status").value("404"));
        }
    }

    // ---- create ----

    @Test
    void createReturnsTheWholeUser() throws Exception {
        send(post("/scim/v2/Users").contentType(SCIM_JSON).content(NEW_USER.formatted(userName)))
                .andExpect(status().isCreated())
                .andExpect(content().contentType(SCIM_JSON))
                .andExpect(header().string("Location", containsString("https://scim.invalid/scim/v2/Users/")))
                .andExpect(jsonPath("$.schemas[0]").value("urn:ietf:params:scim:schemas:core:2.0:User"))
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.externalId").value("entra-1"))
                .andExpect(jsonPath("$.userName").value(userName))
                .andExpect(jsonPath("$.displayName").value("Adrian Test"))
                .andExpect(jsonPath("$.name.givenName").value("Adrian"))
                .andExpect(jsonPath("$.name.familyName").value("Test"))
                .andExpect(jsonPath("$.emails[0].value").value("work@example.com"))
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.meta.resourceType").value("User"));

        assertThat(lastEvent().operation()).isEqualTo(Operation.CREATE);
        assertThat(lastEvent().httpStatus()).isEqualTo(201);
        assertThat(lastEvent().userName()).isEqualTo(userName);
    }

    @Test
    void plainJsonIsAcceptedAndMissingValuesAreLeftOut() throws Exception {
        send(post("/scim/v2/Users").contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                .content("{\"userName\": \"adrian-minimal\"}"))
                .andExpect(status().isCreated())
                .andExpect(content().contentType(SCIM_JSON))
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(content().string(not(containsString("null"))));
    }

    @Test
    void aTakenUserNameIsAConflict() throws Exception {
        createUser();

        send(post("/scim/v2/Users").contentType(SCIM_JSON).content(NEW_USER.formatted(userName.toUpperCase())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.scimType").value("uniqueness"));

        assertThat(store.all()).hasSize(1);
        assertThat(lastEvent().operation()).isEqualTo(Operation.CREATE);
        assertThat(lastEvent().httpStatus()).isEqualTo(409);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"userName\": \" \"}", "[]", "not json", "", "{\"userName\": {\"a\": 1}}"})
    void invalidUsersAreRefused(String body) throws Exception {
        send(post("/scim/v2/Users").contentType(SCIM_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(SCIM_JSON));

        assertThat(store.all()).isEmpty();
    }

    // ---- change ----

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"op\": \"Replace\", \"path\": \"active\", \"value\": \"False\"}",
            "{\"op\": \"replace\", \"path\": \"active\", \"value\": false}",
            "{\"op\": \"Replace\", \"path\": \"active\", \"value\": [{\"value\": \"False\"}]}",
            "{\"op\": \"replace\", \"value\": {\"active\": false}}",
            "{\"op\": \"Add\", \"value\": {\"active\": \"false\"}}"})
    void deactivatesAUserHoweverEntraWritesIt(String operation) throws Exception {
        String id = createUser();

        patchUser(id, operation).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));

        assertThat(lastEvent().operation()).isEqualTo(Operation.DEACTIVATE);
        assertThat(lastEvent().userId()).isEqualTo(id);
        assertThat(lastEvent().active()).isFalse();
        // A deactivated user can still be found, and deactivating again is not a new deactivation.
        search("userName eq \"" + userName + "\"").andExpect(jsonPath("$.Resources[0].active").value(false));
        patchUser(id, operation).andExpect(status().isOk());
        assertThat(lastEvent().operation()).isEqualTo(Operation.UPDATE);
    }

    @Test
    void reactivatesAUser() throws Exception {
        String id = createUser();
        patchUser(id, "{\"op\": \"Replace\", \"path\": \"active\", \"value\": \"False\"}");

        patchUser(id, "{\"op\": \"Replace\", \"path\": \"active\", \"value\": \"True\"}")
                .andExpect(jsonPath("$.active").value(true));
    }

    @Test
    void patchChangesSingleAttributes() throws Exception {
        String id = createUser();

        patchUser(id, """
                {"op": "Replace", "path": "displayName", "value": "New Name"},
                {"op": "Replace", "path": "name.givenName", "value": "New"},
                {"op": "Add", "path": "emails[type eq \\"work\\"].value", "value": "new@example.com"},
                {"op": "Replace", "path": "urn:ietf:params:scim:schemas:core:2.0:User:externalId", "value": "entra-2"},
                {"op": "Replace", "path": "emails[type eq \\"home\\"].value", "value": "ignored@example.com"},
                {"op": "Add", "path": "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department",
                 "value": "ignored"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("New Name"))
                .andExpect(jsonPath("$.name.givenName").value("New"))
                .andExpect(jsonPath("$.name.familyName").value("Test"))
                .andExpect(jsonPath("$.emails[0].value").value("new@example.com"))
                .andExpect(jsonPath("$.externalId").value("entra-2"))
                .andExpect(jsonPath("$.userName").value(userName));
        assertThat(lastEvent().operation()).isEqualTo(Operation.UPDATE);
    }

    @Test
    void patchWithoutPathAcceptsNestedAndDottedNames() throws Exception {
        String id = createUser();

        patchUser(id, """
                {"op": "replace", "value": {"displayName": "New Name", "name.givenName": "New",
                 "name": {"familyName": "Family"}, "emails[type eq \\"work\\"].value": "new@example.com"}}""")
                .andExpect(jsonPath("$.displayName").value("New Name"))
                .andExpect(jsonPath("$.name.givenName").value("New"))
                .andExpect(jsonPath("$.name.familyName").value("Family"))
                .andExpect(jsonPath("$.emails[0].value").value("new@example.com"));
    }

    @Test
    void patchRemovesAttributes() throws Exception {
        String id = createUser();

        patchUser(id, "{\"op\": \"Remove\", \"path\": \"displayName\"}, {\"op\": \"Remove\", \"path\": \"emails\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").doesNotExist())
                .andExpect(jsonPath("$.emails").doesNotExist());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"op\": \"Replace\", \"path\": \"active\", \"value\": \"maybe\"}",
            "{\"op\": \"Remove\", \"path\": \"active\"}",
            "{\"op\": \"Remove\", \"path\": \"userName\"}",
            "{\"op\": \"Remove\"}",
            "{\"op\": \"Replace\"}",
            "{\"op\": \"Move\", \"path\": \"displayName\", \"value\": \"x\"}"})
    void anInvalidPatchChangesNothingAtAll(String operation) throws Exception {
        String id = createUser();
        ScimUser before = store.find(id).orElseThrow();

        patchUser(id, "{\"op\": \"Replace\", \"path\": \"displayName\", \"value\": \"Changed\"}, " + operation)
                .andExpect(status().isBadRequest());

        assertThat(store.find(id)).contains(before);
    }

    @Test
    void renamingToATakenNameIsAConflict() throws Exception {
        String id = createUser();
        createUser("adrian-taken");

        patchUser(id, "{\"op\": \"Replace\", \"path\": \"userName\", \"value\": \"adrian-taken\"}")
                .andExpect(status().isConflict());
    }

    @Test
    void putReplacesTheUserButDoesNotReactivateByAccident() throws Exception {
        String id = createUser();
        send(put("/scim/v2/Users/" + id).contentType(SCIM_JSON)
                .content("{\"userName\": \"adrian-new\", \"active\": false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.userName").value("adrian-new"))
                .andExpect(jsonPath("$.displayName").doesNotExist())
                .andExpect(jsonPath("$.active").value(false));
        assertThat(lastEvent().operation()).isEqualTo(Operation.DEACTIVATE);

        send(put("/scim/v2/Users/" + id).contentType(SCIM_JSON).content("{\"userName\": \"adrian-new\"}"))
                .andExpect(jsonPath("$.active").value(false));
    }

    @Test
    void deletedUsersAreGone() throws Exception {
        String id = createUser();

        send(delete("/scim/v2/Users/" + id)).andExpect(status().isNoContent()).andExpect(content().string(""));
        assertThat(lastEvent().operation()).isEqualTo(Operation.DELETE);
        assertThat(lastEvent().userName()).isEqualTo(userName);

        send(get("/scim/v2/Users/" + id)).andExpect(status().isNotFound());
        createUser(); // the name is free again
    }

    // ---- other addresses ----

    @Test
    void describesWhatItSupports() throws Exception {
        send(get("/scim/v2/ServiceProviderConfig"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(SCIM_JSON))
                .andExpect(jsonPath("$.patch.supported").value(true))
                .andExpect(jsonPath("$.filter.supported").value(true))
                .andExpect(jsonPath("$.bulk.supported").value(false))
                .andExpect(jsonPath("$.authenticationSchemes[0].type").value("oauthbearertoken"));
    }

    @Test
    void unsupportedAddressesGetAScimErrorAndAreRecorded() throws Exception {
        send(get("/scim/v2/Groups")).andExpect(status().isNotFound()).andExpect(content().contentType(SCIM_JSON));

        assertThat(lastEvent().path()).isEqualTo("/scim/v2/Groups");
        assertThat(lastEvent().httpStatus()).isEqualTo(404);
    }

    @Test
    void otherContentTypesAreRefused() throws Exception {
        send(post("/scim/v2/Users").contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentType(SCIM_JSON));
    }

    @Test
    void theEventLogKeepsOnlyTheLatestEntries() throws Exception {
        for (int i = 0; i < ScimStore.MAX_EVENTS + 5; i++) {
            store.record(new ScimEvent(null, "GET", "/" + i, Operation.READ, null, null, null, 200));
        }

        assertThat(store.events()).hasSize(ScimStore.MAX_EVENTS);
        assertThat(store.events().getFirst().path()).isEqualTo("/5");
    }

    // ---- inspection ----

    @Test
    void theSignedInAdminCanInspectAndCreateATokenThatWorks() throws Exception {
        createUser();
        String body = mvc.perform(post("/api/scim/token/generate").session(MockMicrosoft.signedInSession()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString();

        send(get("/scim/v2/Users")).andExpect(status().isUnauthorized()); // the old token
        token = JsonPath.read(body, "$.token");
        send(get("/scim/v2/Users")).andExpect(status().isOk());

        mvc.perform(get("/api/scim/users").session(MockMicrosoft.signedInSession()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].userName").value(userName));
        mvc.perform(get("/api/scim/events").session(MockMicrosoft.signedInSession()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[-1].operation").value("READ"))
                .andExpect(content().string(not(containsString(token))));
    }

    /** The tunnel makes these addresses public, so knowing the URL must not be enough. */
    @Test
    void inspectionNeedsAnAdminAndTheScimTokenIsNotEnough() throws Exception {
        for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[] {
                post("/api/scim/token/generate"), get("/api/scim/users"), get("/api/scim/events")}) {
            send(request).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("NotSignedIn"));
        }
        assertThat(tokens.isValid(token)).as("the active token was not replaced").isTrue();
    }

    private String createUser() throws Exception {
        return createUser(userName);
    }

    private String createUser(String name) throws Exception {
        String body = send(post("/scim/v2/Users").contentType(SCIM_JSON).content(NEW_USER.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    private ResultActions patchUser(String id, String operations) throws Exception {
        return send(patch("/scim/v2/Users/" + id).contentType(SCIM_JSON).content("""
                {"schemas": ["urn:ietf:params:scim:api:messages:2.0:PatchOp"], "Operations": [%s]}"""
                .formatted(operations)));
    }

    private ResultActions search(String filter) throws Exception {
        return send(get("/scim/v2/Users").param("filter", filter)).andExpect(status().isOk());
    }

    private ResultActions send(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + token));
    }

    private ScimEvent lastEvent() {
        return store.events().getLast();
    }
}
