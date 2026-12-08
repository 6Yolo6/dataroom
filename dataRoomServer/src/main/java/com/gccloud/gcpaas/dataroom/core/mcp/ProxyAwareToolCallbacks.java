package com.gccloud.gcpaas.dataroom.core.mcp;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.ai.tool.method.MethodToolCallback;
import org.springframework.ai.tool.support.ToolDefinitions;
import org.springframework.ai.tool.support.ToolUtils;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.util.ReflectionUtils;

import java.util.ArrayList;
import java.util.List;

/** Reads signatures from the original class while invoking the secured Spring proxy. */
public final class ProxyAwareToolCallbacks {

    private ProxyAwareToolCallbacks() { }

    public static ToolCallback[] from(Object... toolObjects) {
        List<ToolCallback> callbacks = new ArrayList<>();
        for (Object toolObject : toolObjects) {
            Class<?> targetClass = AopProxyUtils.ultimateTargetClass(toolObject);
            for (var method : ReflectionUtils.getUniqueDeclaredMethods(targetClass)) {
                if (!ReflectionUtils.USER_DECLARED_METHODS.matches(method)
                        || AnnotationUtils.findAnnotation(method, Tool.class) == null) {
                    continue;
                }
                // Never unwrap the invocation target: Shiro and transaction advice must run.
                callbacks.add(MethodToolCallback.builder()
                        .toolDefinition(ToolDefinitions.from(method))
                        .toolMetadata(ToolMetadata.from(method))
                        .toolMethod(method)
                        .toolObject(toolObject)
                        .toolCallResultConverter(ToolUtils.getToolCallResultConverter(method))
                        .build());
            }
        }
        ToolCallback[] result = callbacks.toArray(ToolCallback[]::new);
        List<String> duplicateNames = ToolUtils.getDuplicateToolNames(result);
        if (!duplicateNames.isEmpty()) {
            throw new IllegalArgumentException("Duplicate MCP tool names: " + duplicateNames);
        }
        return result;
    }
}
