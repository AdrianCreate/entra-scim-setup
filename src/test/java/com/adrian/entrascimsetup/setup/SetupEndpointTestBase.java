package com.adrian.entrascimsetup.setup;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.adrian.entrascimsetup.MockMicrosoft;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

/** Only requests announced with {@code expect} are allowed: any other call, such as an unwanted delete, fails. */
@SpringBootTest(properties = {
        "app.resource-prefix=adrian-",
        "entra.tenant-id=test-tenant",
        "entra.client-id=" + SetupEndpointTestBase.SIGN_IN_APP_ID,
        "entra.client-secret=test-secret",
        "entra.redirect-uri=http://localhost:8080/auth/callback",
        "entra.non-gallery-template-id=template-1",
        "graph.base-url=https://graph.invalid/v1.0",
        "scim.public-base-url=https://scim.invalid",
        "scim.target-domain=@example.com"
})
@AutoConfigureMockMvc
@Import(MockMicrosoft.class)
abstract class SetupEndpointTestBase {

    static final String SIGN_IN_APP_ID = "sign-in-app-id";

    static final String SEARCH_SPS =
            "/servicePrincipals?$filter=displayName%20eq%20'adrian-scim-app'&$select=id,appId,displayName,appRoles";
    static final String SEARCH_GROUPS = "/groups?$filter=displayName%20eq%20'adrian-scim-group'"
            + "&$select=id,displayName,groupTypes,membershipRule";

    /** Same shape as in the real tenant: two roles without a value. */
    static final String OUR_SP = """
            {"id": "sp-1", "appId": "app-id-1", "displayName": "adrian-scim-app", "appRoles": [
              {"id": "role-b", "value": null, "displayName": "msiam_access", "isEnabled": true,
               "allowedMemberTypes": ["User"]},
              {"id": "role-a", "value": null, "displayName": "User", "isEnabled": true,
               "allowedMemberTypes": ["User"]}]}""";

    @Autowired
    MockMvc mvc;
    @Autowired
    MockRestServiceServer microsoft;

    @BeforeEach
    void reset() {
        microsoft.reset();
    }

    @AfterEach
    void allExpectedCallsWereMade() {
        microsoft.verify();
    }

    void expect(HttpMethod method, String path, ResponseCreator response) {
        microsoft.expect(requestTo("https://graph.invalid/v1.0" + path))
                .andExpect(method(method))
                .andRespond(response);
    }

    static ResponseCreator json(String body) {
        return withSuccess(body, MediaType.APPLICATION_JSON);
    }

    static ResponseCreator found(String... objects) {
        return json("{\"value\": [" + String.join(",", objects) + "]}");
    }

    static String object(String id, String appId, String displayName) {
        return "{\"id\": \"%s\", \"appId\": \"%s\", \"displayName\": \"%s\"}".formatted(id, appId, displayName);
    }

    static ResponseCreator error(int status, String code) {
        return withStatus(HttpStatus.valueOf(status)).header("request-id", "req-1")
                .body("{\"error\": {\"code\": \"%s\", \"message\": \"some message\"}}".formatted(code));
    }
}
