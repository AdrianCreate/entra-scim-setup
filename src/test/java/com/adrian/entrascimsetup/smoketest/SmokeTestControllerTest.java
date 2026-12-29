package com.adrian.entrascimsetup.smoketest;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.adrian.entrascimsetup.MockMicrosoft;
import com.adrian.entrascimsetup.auth.SignedInToken;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "app.resource-prefix=adrian-",
        "entra.tenant-id=test-tenant",
        "entra.client-id=test-client",
        "entra.client-secret=test-secret",
        "entra.redirect-uri=http://localhost:8080/auth/callback",
        "entra.non-gallery-template-id=template-1",
        "graph.base-url=https://graph.invalid/v1.0",
        "scim.public-base-url=https://scim.invalid",
        "scim.target-domain="
})
@AutoConfigureMockMvc
@Import(MockMicrosoft.class)
class SmokeTestControllerTest {

    private static final String ACCESS_TOKEN = "fake-access-token";
    private static final String ME = "/me?$select=displayName,userPrincipalName";
    private static final String TEMPLATE = "/applicationTemplates/template-1";
    private static final String ORGANIZATION = "/organization?$select=id,displayName";
    private static final String LICENSES = "/subscribedSkus?$select=skuPartNumber,capabilityStatus";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private MockRestServiceServer microsoft;

    @BeforeEach
    void reset() {
        microsoft.reset();
    }

    /** Any request that was not expected, such as a write, fails the test. */
    @AfterEach
    void onlyExpectedCallsWereMade() {
        microsoft.verify();
    }

    @Test
    void requiresSignInAndSendsNothingWithoutIt() throws Exception {
        mvc.perform(get("/api/entra/smoke-test"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("NotSignedIn"))
                .andExpect(jsonPath("$.message").value(containsString("/auth/login")));
    }

    @Test
    void anExpiredSignInIsNotUsed() throws Exception {
        mvc.perform(get("/api/entra/smoke-test").session(signedInUntil(Instant.now().minusSeconds(1))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("NotSignedIn"));
    }

    @Test
    void reportsTenantDetails() throws Exception {
        expectGet(ME, json("{\"displayName\": \"Test Admin\", \"userPrincipalName\": \"admin@test.invalid\"}"));
        expectGet(TEMPLATE, json("""
                {"id": "template-1", "displayName": "Some name", "supportedProvisioningTypes": ["sync"]}"""));
        expectGet(ORGANIZATION, json("{\"value\": [{\"id\": \"org-1\", \"displayName\": \"Test Org\"}]}"));
        expectGet(LICENSES, json("""
                {"value": [{"skuPartNumber": "AAD_PREMIUM_P2", "capabilityStatus": "Enabled"}]}"""));

        mvc.perform(get("/api/entra/smoke-test").session(signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passed").value(true))
                .andExpect(jsonPath("$.signedInUser.data.userPrincipalName").value("admin@test.invalid"))
                .andExpect(jsonPath("$.nonGalleryTemplate.data.displayName").value("Some name"))
                .andExpect(jsonPath("$.nonGalleryTemplate.data.supportedProvisioningTypes[0]").value("sync"))
                .andExpect(jsonPath("$.organization.data[0].displayName").value("Test Org"))
                .andExpect(jsonPath("$.licenses.data[0].skuPartNumber").value("AAD_PREMIUM_P2"))
                .andExpect(content().string(not(containsString(ACCESS_TOKEN))));
    }

    @Test
    void missingPermissionForOptionalDetailsDoesNotFailTheTest() throws Exception {
        ResponseCreator denied = withStatus(HttpStatus.FORBIDDEN).header("request-id", "req-1")
                .body("{\"error\": {\"code\": \"Authorization_RequestDenied\", \"message\": \"Insufficient privileges\"}}");
        expectGet(ME, json("{\"displayName\": \"Test Admin\"}"));
        expectGet(TEMPLATE, json("{\"id\": \"template-1\"}"));
        expectGet(ORGANIZATION, denied);
        expectGet(LICENSES, denied);

        mvc.perform(get("/api/entra/smoke-test").session(signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passed").value(true))
                .andExpect(jsonPath("$.licenses.status").value("NOT_PERMITTED"))
                .andExpect(jsonPath("$.licenses.problem.code").value("Authorization_RequestDenied"))
                .andExpect(jsonPath("$.licenses.problem.requestId").value("req-1"));
    }

    @Test
    void failureOfARequiredCheckIsReported() throws Exception {
        expectGet(ME, json("{\"displayName\": \"Test Admin\"}"));
        expectGet(TEMPLATE, withStatus(HttpStatus.NOT_FOUND)
                .body("{\"error\": {\"code\": \"ResourceNotFound\", \"message\": \"No such template\"}}"));
        expectGet(ORGANIZATION, json("{\"value\": []}"));
        expectGet(LICENSES, json("{\"value\": []}"));

        mvc.perform(get("/api/entra/smoke-test").session(signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passed").value(false))
                .andExpect(jsonPath("$.nonGalleryTemplate.status").value("FAILED"))
                .andExpect(jsonPath("$.nonGalleryTemplate.problem.httpStatus").value(404));
    }

    @Test
    void tokenRejectedByGraphMeansSignInAgain() throws Exception {
        expectGet(ME, withStatus(HttpStatus.UNAUTHORIZED)
                .body("{\"error\": {\"code\": \"InvalidAuthenticationToken\", \"message\": \"Token expired\"}}"));

        mvc.perform(get("/api/entra/smoke-test").session(signedIn()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("InvalidAuthenticationToken"));
    }

    private void expectGet(String path, ResponseCreator response) {
        microsoft.expect(requestTo("https://graph.invalid/v1.0" + path))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + ACCESS_TOKEN))
                .andRespond(response);
    }

    private static ResponseCreator json(String body) {
        return withSuccess(body, MediaType.APPLICATION_JSON);
    }

    private static MockHttpSession signedIn() {
        return signedInUntil(Instant.now().plusSeconds(3600));
    }

    private static MockHttpSession signedInUntil(Instant expiresAt) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SignedInToken.class.getName(),
                new SignedInToken(ACCESS_TOKEN, expiresAt, List.of("User.Read")));
        return session;
    }
}
