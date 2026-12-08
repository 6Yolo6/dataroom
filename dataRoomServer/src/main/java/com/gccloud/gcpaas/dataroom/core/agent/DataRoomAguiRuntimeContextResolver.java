package com.gccloud.gcpaas.dataroom.core.agent;

import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.agui.runtime.AguiRuntimeContextRequest;
import io.agentscope.core.agui.runtime.AguiRuntimeContextResolver;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang3.StringUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * Resolves the identity captured on the authenticated servlet request before the executor handoff.
 * Client headers, forwardedProps and worker-thread Shiro state cannot establish an Agent identity.
 */
@Component
@ConditionalOnProperty(prefix = "dataroom.agent", name = "enabled", havingValue = "true", matchIfMissing = true)
public class DataRoomAguiRuntimeContextResolver implements AguiRuntimeContextResolver {
    // AgentScope 2.0.5's resume coordinator keys interrupts/runs by raw threadId alone.
    // Claim before it executes, and retain claims until process restart alongside that coordinator.
    private static final int MAX_THREAD_CLAIMS = 100_000;
    private final Map<String, String> threadOwners = new HashMap<>();
    @Resource
    private InternalMcpTokenService internalMcpTokenService;

    @Override
    public RuntimeContext resolve(AguiRuntimeContextRequest<?> request) {
        if (!(request.getNativeRequest() instanceof HttpServletRequest servletRequest)
                || !(servletRequest.getAttribute(DataRoomAguiAuthorizationInterceptor.CALLER_ATTRIBUTE)
                instanceof InternalMcpTokenService.CallerIdentity caller)) {
            throw new DataRoomException("缺少已验证的智能体用户身份", 403);
        }
        internalMcpTokenService.requireCaller(caller);
        claimThread(request.getInput() == null ? null : request.getInput().getThreadId(), caller.userId());
        return RuntimeContext.builder()
                .userId(caller.userId())
                .build();
    }

    private synchronized void claimThread(String threadId, String userId) {
        if (StringUtils.isBlank(threadId) || threadId.length() > 100) {
            throw new DataRoomException("智能体任务标识长度必须为 1–100 个字符", 400);
        }
        String owner = threadOwners.get(threadId);
        if (owner != null && !owner.equals(userId)) {
            throw new DataRoomException("当前用户无法使用此智能体任务，请新建任务", 403);
        }
        if (owner == null) {
            if (threadOwners.size() >= MAX_THREAD_CLAIMS) {
                throw new DataRoomException("智能体任务容量已满，请联系管理员重启服务后新建任务", 503);
            }
            threadOwners.put(threadId, userId);
        }
    }
}
