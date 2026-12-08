package com.gccloud.gcpaas.core.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gccloud.gcpaas.dataroom.core.mcp.ProxyAwareToolCallbacks;
import com.gccloud.gcpaas.dataroom.core.mcp.SchemaInlineToolCallback;
import com.gccloud.gcpaas.dataroom.core.page.PageController;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.aop.framework.ProxyFactory;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ProxyAwareToolCallbacksTest {

    @Test
    void nestedControllerProxiesKeepOriginalParameterNamesAndPolymorphicSchemas() throws Exception {
        Object proxy = proxy(proxy(new PageController(), invocation -> invocation.proceed()),
                invocation -> invocation.proceed());
        ToolCallback callback = Arrays.stream(ProxyAwareToolCallbacks.from(proxy))
                .filter(tool -> tool.getToolDefinition().name().equals("updatePageConfig"))
                .findFirst().orElseThrow();
        var schema = new ObjectMapper().readTree(new SchemaInlineToolCallback(callback)
                .getToolDefinition().inputSchema());
        assertTrue(schema.path("properties").has("pageStage"));
        assertTrue(schema.path("properties").path("pageStage").path("properties").has("pageConfig"));
        assertFalse(schema.toString().contains("$ref"));
    }

    @Test
    void toolInvocationRetainsBothProxyInterceptors() {
        AtomicInteger adviceCalls = new AtomicInteger();
        MethodInterceptor advice = invocation -> { adviceCalls.incrementAndGet(); return invocation.proceed(); };
        Object proxy = proxy(proxy(new EchoTool(), advice), advice);
        ToolCallback callback = ProxyAwareToolCallbacks.from(proxy)[0];
        assertTrue(callback.call("{\"value\":\"checked\"}").contains("checked"));
        assertEquals(2, adviceCalls.get());
    }

    @Test
    void toolInvocationCannotBypassDenyingProxy() {
        EchoTool target = new EchoTool();
        Object proxy = proxy(proxy(target, invocation -> { throw new SecurityException("denied"); }),
                invocation -> invocation.proceed());
        ToolCallback callback = ProxyAwareToolCallbacks.from(proxy)[0];
        assertThrows(RuntimeException.class, () -> callback.call("{\"value\":\"forbidden\"}"));
        assertEquals(0, target.calls);
    }

    private Object proxy(Object target, MethodInterceptor interceptor) {
        ProxyFactory factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(interceptor);
        return factory.getProxy();
    }

    public static class EchoTool {
        int calls;

        @Tool(description = "Echo after authorization")
        public String echo(String value) { calls++; return value; }
    }
}
