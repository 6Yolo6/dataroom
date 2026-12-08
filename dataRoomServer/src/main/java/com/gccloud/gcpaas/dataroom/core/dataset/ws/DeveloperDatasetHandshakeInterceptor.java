package com.gccloud.gcpaas.dataroom.core.dataset.ws;

import com.gccloud.gcpaas.dataroom.core.page.access.PageAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

/** Live subscriptions currently have system-wide dataset scope, so only data developers may open them. */
@Component
@RequiredArgsConstructor
public class DeveloperDatasetHandshakeInterceptor implements HandshakeInterceptor {
    private final PageAccessService pageAccessService;

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        if (pageAccessService.isDeveloper()) return true;
        response.setStatusCode(HttpStatus.FORBIDDEN);
        return false;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) { }
}
