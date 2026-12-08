package com.gccloud.gcpaas.dataroom.core.agent;

import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import io.agentscope.core.agent.Agent;
import io.agentscope.spring.boot.agui.common.ThreadSessionManager;
import org.apache.commons.lang3.StringUtils;

import java.util.function.BiFunction;
import java.util.function.Supplier;

/** Uses the explicit, server-resolved userId supplied by AG-UI, never a worker ThreadLocal. */
public class UserBoundAguiSessionManager extends ThreadSessionManager {
    private final InternalMcpTokenService tokens;
    private final BiFunction<String, String, Agent> factory;

    public UserBoundAguiSessionManager(int maxSessions, int timeoutMinutes,
                                     InternalMcpTokenService tokens, BiFunction<String, String, Agent> factory) {
        super(maxSessions, timeoutMinutes);
        this.tokens = tokens;
        this.factory = factory;
    }

    @Override
    public Agent getOrCreateAgent(String userId, String threadId, String agentId, Supplier<Agent> unusedFactory) {
        tokens.requireDeveloperUser(userId);
        if (StringUtils.isBlank(threadId)) {
            throw new DataRoomException("智能体任务标识不能为空", 400);
        }
        return super.getOrCreateAgent(userId, threadId, agentId, () -> factory.apply(userId, agentId));
    }
}
