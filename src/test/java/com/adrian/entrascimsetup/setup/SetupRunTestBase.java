package com.adrian.entrascimsetup.setup;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.adrian.entrascimsetup.MockMicrosoft;
import com.adrian.entrascimsetup.scim.ScimTokenService;
import com.jayway.jsonpath.JsonPath;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.ResultActions;

/** Runs the setup on the test's own thread unless a test decides otherwise. */
@Import(SetupRunTestBase.ExecutorForTests.class)
abstract class SetupRunTestBase extends SetupEndpointTestBase {

    static final String RUN = "/api/entra/setup/run";
    static final String LATEST = "/api/entra/setup/latest";
    static final String FALLBACK = "/api/entra/setup/fallback-token";

    @Autowired
    SwitchableExecutor background;
    @Autowired
    ScimTokenService tokens;
    @Autowired
    ScimSetupOrchestrator orchestrator;

    static class SwitchableExecutor implements Executor {

        Executor target;

        @Override
        public void execute(Runnable task) {
            target.execute(task);
        }
    }

    @TestConfiguration
    static class ExecutorForTests {

        @Bean
        @Primary
        SwitchableExecutor switchableExecutor() {
            return new SwitchableExecutor();
        }
    }

    @BeforeEach
    void runImmediately() {
        background.target = Runnable::run;
    }

    ResultActions postAsAdmin(String path) throws Exception {
        return mvc.perform(post(path).session(MockMicrosoft.signedInSession()));
    }

    ResultActions getAsAdmin(String path) throws Exception {
        return mvc.perform(get(path).session(MockMicrosoft.signedInSession()));
    }

    static String read(ResultActions response, String jsonPath) throws Exception {
        return JsonPath.read(response.andReturn().getResponse().getContentAsString(), jsonPath);
    }
}
