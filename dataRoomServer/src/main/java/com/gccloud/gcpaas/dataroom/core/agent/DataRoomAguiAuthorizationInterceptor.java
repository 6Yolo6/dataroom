package com.gccloud.gcpaas.dataroom.core.agent;

import com.gccloud.gcpaas.dataroom.core.agent.InternalMcpTokenService.CallerIdentity;
import com.gccloud.gcpaas.dataroom.core.util.LoginUserUtils;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/** Captures server-verified identity before the starter hands work to its executor. */
public class DataRoomAguiAuthorizationInterceptor implements HandlerInterceptor {
    public static final String CALLER_ATTRIBUTE = DataRoomAguiAuthorizationInterceptor.class.getName() + ".caller";
    private final InternalMcpTokenService tokens;

    public DataRoomAguiAuthorizationInterceptor(InternalMcpTokenService tokens) {
        this.tokens = tokens;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (request.getDispatcherType() == DispatcherType.ASYNC
                && request.getAttribute(CALLER_ATTRIBUTE) instanceof CallerIdentity caller) {
            tokens.requireCaller(caller);
        } else {
            request.setAttribute(CALLER_ATTRIBUTE, tokens.captureCaller(LoginUserUtils.getCurrentUser()));
        }
        return true;
    }
}
