package com.gccloud.gcpaas.dataroom.core.agent;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.agui.adapter.AguiAgentAdapter;
import io.agentscope.core.agui.adapter.AguiAgentAdapterFactory;
import io.agentscope.core.agui.event.AguiEvent;
import io.agentscope.core.agui.model.RunAgentInput;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Flux;

/** Keeps the SDK protocol processor and adds an explicit, run-scoped cancellation boundary. */
@Configuration
@ConditionalOnProperty(prefix = "dataroom.agent", name = "enabled", havingValue = "true", matchIfMissing = true)
public class DataRoomAguiCancellationConfiguration {
    @Bean
    public AguiAgentAdapterFactory dataRoomCancellationAdapterFactory(AgentRunCancellationService runs) {
        return (agent, config) -> new AguiAgentAdapter(agent, config) {
            @Override
            public Flux<AguiEvent> run(RunAgentInput input, RuntimeContext context) {
                return runs.bind(input, context, () -> super.run(input, context));
            }
        };
    }
}
