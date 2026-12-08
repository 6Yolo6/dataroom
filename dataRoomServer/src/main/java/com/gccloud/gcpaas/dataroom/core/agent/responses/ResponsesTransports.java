package com.gccloud.gcpaas.dataroom.core.agent.responses;

import io.agentscope.core.model.transport.HttpTransport;
import io.agentscope.core.model.transport.HttpTransportConfig;
import io.agentscope.core.model.transport.HttpTransportFactory;
import io.agentscope.core.model.transport.JdkHttpTransport;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** Reuse dedicated Responses clients without changing the transport used by MCP or other providers. */
final class ResponsesTransports {
    private static final Map<Integer, HttpTransport> CLIENTS = new HashMap<>();

    private ResponsesTransports() {}

    static synchronized HttpTransport forTimeout(int seconds) {
        if (seconds < 1 || seconds > 1800) throw new IllegalArgumentException("Responses timeout must be 1..1800 seconds");
        return CLIENTS.computeIfAbsent(seconds, value -> {
            Duration timeout = Duration.ofSeconds(value);
            // In AgentScope's streaming path responseTimeout covers first data, then
            // streamIdleTimeout resets per event. readTimeout only caps non-streaming requests.
            HttpTransport transport = JdkHttpTransport.builder().config(HttpTransportConfig.builder()
                    .connectTimeout(Duration.ofSeconds(Math.min(value, 30)))
                    .responseTimeout(timeout).streamIdleTimeout(timeout).readTimeout(timeout).build()).build();
            HttpTransportFactory.register(transport);
            return transport;
        });
    }
}
