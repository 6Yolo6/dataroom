package com.gccloud.gcpaas.core.dataset.ws;

import com.gccloud.gcpaas.dataroom.core.dataset.ws.DeveloperDatasetHandshakeInterceptor;
import com.gccloud.gcpaas.dataroom.core.page.access.PageAccessService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpResponse;
import java.util.HashMap;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeveloperDatasetHandshakeInterceptorTest {
    @Test
    void restrictedViewersCannotBypassPageQueriesThroughWebSocketSubscriptions() {
        PageAccessService access = mock(PageAccessService.class);
        ServerHttpResponse response = mock(ServerHttpResponse.class);
        var interceptor = new DeveloperDatasetHandshakeInterceptor(access);
        assertFalse(interceptor.beforeHandshake(null, response, null, new HashMap<>()));
        verify(response).setStatusCode(HttpStatus.FORBIDDEN);
        when(access.isDeveloper()).thenReturn(true);
        assertTrue(interceptor.beforeHandshake(null, response, null, new HashMap<>()));
    }
}
