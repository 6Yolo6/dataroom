package com.gccloud.gcpaas.dataroom.core.agent;

import com.gccloud.gcpaas.dataroom.core.agent.responses.ResponsesModel;
import io.agentscope.core.model.Model;
import io.agentscope.core.agent.Agent;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ResponsesProviderConfigurationTest {
    private Model create(String provider) {
        AgentProperties.Model config=new AgentProperties.Model();
        config.setApiKey("local-test-key");config.setModelName("test-model");config.setBaseUrl("http://127.0.0.1:19000/v1");config.setProvider(provider);
        return ReflectionTestUtils.invokeMethod(new DataRoomAgentConfiguration(),"buildModel",config);
    }
    @Test void responsesSelectsNativeResponsesModel() { assertInstanceOf(ResponsesModel.class,create("responses")); }
    @Test void chatCompletionsStillSelectsExistingAdapter() { assertInstanceOf(OpenAIChatModel.class,create("openai")); }
    @Test void unknownProviderCannotSilentlyUseDashScope() { assertThrows(IllegalArgumentException.class,()->create("response-typo")); }
    @Test void agentModulesLoadFromCompatibleArtifact() {
        for (Class<?> type : new Class<?>[] { Model.class, io.agentscope.harness.agent.HarnessAgent.class,
                io.agentscope.spring.boot.agui.mvc.AguiMvcController.class, OpenAIChatModel.class }) {
            assertTrue(type.getProtectionDomain().getCodeSource().getLocation().toString().contains("dataRoom-agent-compat"),
                    () -> "Unisolated AgentScope module: " + type.getName());
        }
    }
    @Test void responsesBuildsCompleteHarness(@TempDir Path workspace) {
        AgentProperties properties = new AgentProperties();
        properties.getModel().setProvider("responses");
        properties.getModel().setApiKey("local-test-key");
        properties.getModel().setModelName("test-model");
        properties.getModel().setBaseUrl("http://127.0.0.1:19000/v1");
        DataRoomAgentConfiguration configuration = new DataRoomAgentConfiguration();
        ReflectionTestUtils.setField(configuration, "agentProperties", properties);
        ReflectionTestUtils.setField(configuration, "workspacePath", workspace);
        Agent agent = ReflectionTestUtils.invokeMethod(configuration, "createAgent");
        assertNotNull(agent);
    }
}
