package com.gccloud.gcpaas.dataroom.core.agent;

import io.agentscope.spring.boot.agui.common.AguiProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Applies the same local developer gate to all AG-UI URL variants. */
@Configuration
@ConditionalOnProperty(prefix = "dataroom.agent", name = "enabled", havingValue = "true", matchIfMissing = true)
public class DataRoomAguiWebConfiguration implements WebMvcConfigurer {
    private final InternalMcpTokenService tokens;
    private final AguiProperties properties;

    public DataRoomAguiWebConfiguration(InternalMcpTokenService tokens, AguiProperties properties) {
        this.tokens = tokens;
        this.properties = properties;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        String prefix = properties.getPathPrefix().replaceAll("/+$", "");
        if (!prefix.startsWith("/") || prefix.isBlank()) {
            throw new IllegalArgumentException("AG-UI path prefix must be a non-root absolute path");
        }
        registry.addInterceptor(new DataRoomAguiAuthorizationInterceptor(tokens))
                .addPathPatterns(prefix, prefix + "/**");
    }
}
