package com.adrian.entrascimsetup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** The page itself needs no sign-in, because it contains no data. */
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
class DashboardTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void theStartPageIsTheDashboard() throws Exception {
        // MockMvc does not follow the internal forward, so the second request does.
        mvc.perform(get("/").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("index.html"));
        mvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(header().string("Cache-Control", "no-cache"));

        assertThat(read("/index.html"))
                .contains("Entra ID SCIM Setup", "Sign in with Microsoft", "Run One-Click SCIM Setup",
                        "Clean Up adrian- Resources", "Generate Fresh Fallback Token", "Provision On Demand",
                        "app.js", "styles.css");
        assertThat(read("/styles.css")).contains("--bg-canvas: #05060C;");
    }

    @Test
    void theScriptKeepsTheSecurityRules() throws Exception {
        assertThat(read("/app.js")).doesNotContain("innerHTML", "outerHTML", "insertAdjacentHTML", "document.write",
                "localStorage", "sessionStorage", "document.cookie", "console.", "eval(");
        assertThat(read("/app.js")).contains("'X-Requested-With'");
        assertThat(read("/index.html"))
                .doesNotContainPattern("<script(?![^>]*src=)")
                .doesNotContainPattern("\\son[a-z]+=");
    }

    @Test
    void everyElementTheScriptUsesExists() throws Exception {
        String page = read("/index.html");
        List<String> ids = Pattern.compile("\\$\\('([^']+)'\\)").matcher(read("/app.js")).results()
                .map((MatchResult match) -> match.group(1)).distinct().toList();

        assertThat(ids).hasSizeGreaterThan(20).allSatisfy(id -> assertThat(page).contains("id=\"" + id + "\""));
    }

    private String read(String path) throws Exception {
        return mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }
}
