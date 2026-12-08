package com.gccloud.gcpaas.dataroom.core.agent;

import com.gccloud.gcpaas.dataroom.core.agent.responses.ResponsesModel;
import io.agentscope.core.model.Model;
import io.agentscope.core.agent.Agent;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.harness.agent.tools.ToolsConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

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
        DataRoomAgentConfiguration configuration = spy(new DataRoomAgentConfiguration());
        // Exercise the complete model/Harness construction without opening an MCP network client.
        // Per-user MCP credentials and registration are covered by the identity tests.
        InternalMcpTokenService tokens = mock(InternalMcpTokenService.class);
        ReflectionTestUtils.setField(configuration, "internalMcpTokenService", tokens);
        doReturn(new ToolsConfig()).when(configuration).buildToolsConfig("local-developer-id");
        ReflectionTestUtils.setField(configuration, "agentProperties", properties);
        ReflectionTestUtils.setField(configuration, "workspacePath", workspace);
        Agent agent = ReflectionTestUtils.invokeMethod(configuration, "createAgentForUser",
                "local-developer-id", DataRoomAgentConfiguration.AGENT_ID);
        assertNotNull(agent);
        verify(tokens).requireDeveloperUser("local-developer-id");
        verify(configuration).buildToolsConfig("local-developer-id");
    }
}
