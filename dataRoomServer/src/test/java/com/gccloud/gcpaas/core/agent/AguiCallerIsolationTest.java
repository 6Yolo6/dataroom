package com.gccloud.gcpaas.core.agent;

import com.gccloud.gcpaas.dataroom.core.agent.DataRoomAgentConfiguration;
import com.gccloud.gcpaas.dataroom.core.agent.DataRoomAguiAuthorizationInterceptor;
import com.gccloud.gcpaas.dataroom.core.agent.DataRoomAguiRuntimeContextResolver;
import com.gccloud.gcpaas.dataroom.core.agent.InternalMcpTokenService;
import com.gccloud.gcpaas.dataroom.core.agent.UserBoundAguiSessionManager;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.shiro.LoginUser;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.agui.model.RunAgentInput;
import io.agentscope.core.agui.registry.AguiAgentRegistry;
import io.agentscope.core.agui.runtime.AguiRuntimeContextRequest;
import io.agentscope.spring.boot.agui.common.AguiProperties;
import io.agentscope.spring.boot.agui.common.DefaultAgentResolver;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AguiCallerIsolationTest {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AguiCallerIsolationTest.class);
    @AfterEach
    void clearSubject() {
        ThreadContext.unbindSubject();
    }

    @Test
    void requestIdentitySurvivesExecutorWithoutShiroOrClientRuntimeIdentity() throws Exception {
        InternalMcpTokenService tokens = mock(InternalMcpTokenService.class);
        LoginUser caller = new LoginUser();
        caller.setId("developer-id"); caller.setAccount("developer");
        var identity = new InternalMcpTokenService.CallerIdentity(caller.getId(), caller.getAccount(), null);
        when(tokens.captureCaller(caller)).thenReturn(identity);
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn(caller);
        ThreadContext.bind(subject);
        MockHttpServletRequest servlet = new MockHttpServletRequest("POST", "/dataRoom/agui/run");
        servlet.addHeader("X-User-Id", "administrator-id");
        new DataRoomAguiAuthorizationInterceptor(tokens).preHandle(servlet, new MockHttpServletResponse(), new Object());
        ThreadContext.unbindSubject();
        RunAgentInput input = new RunAgentInput("thread", "run", List.of(), List.of(), List.of(), Map.of(),
                Map.of("userId", "administrator-id", "role", "manager"));
        var request = AguiRuntimeContextRequest.<MockHttpServletRequest>builder()
                .input(input).nativeRequest(servlet).build();
        DataRoomAguiRuntimeContextResolver resolver = resolver(tokens);
        RuntimeContext runtime = CompletableFuture.supplyAsync(() -> resolver.resolve(request)).get(5, TimeUnit.SECONDS);
        assertEquals("developer-id", runtime.getUserId());
        verify(tokens).captureCaller(caller);
        verify(tokens).requireCaller(identity);
    }

    @Test
    void missingServerIdentityCannotFallBackToClientInputOrAnonymous() {
        InternalMcpTokenService tokens = mock(InternalMcpTokenService.class);
        DataRoomAguiRuntimeContextResolver resolver = resolver(tokens);
        MockHttpServletRequest servlet = new MockHttpServletRequest();
        servlet.addHeader("X-User-Id", "administrator-id");
        RunAgentInput input = new RunAgentInput("thread", "run", List.of(), List.of(), List.of(), Map.of(), Map.of());
        assertThrows(DataRoomException.class, () -> resolver.resolve(
                AguiRuntimeContextRequest.<MockHttpServletRequest>builder().input(input).nativeRequest(servlet).build()));
        assertThrows(DataRoomException.class, () -> resolver.resolve(AguiRuntimeContextRequest.builder().input(input).build()));
        verifyNoInteractions(tokens);
    }

    @Test
    void sameThreadIdUsesIndependentPerUserFactoriesAndCannotReuseAnotherUsersAgent() {
        InternalMcpTokenService tokens = mock(InternalMcpTokenService.class);
        Agent alice = mock(Agent.class);
        Agent bob = mock(Agent.class);
        AtomicInteger calls = new AtomicInteger();
        UserBoundAguiSessionManager sessions = new UserBoundAguiSessionManager(10, 30, tokens, (userId, agentId) -> {
            calls.incrementAndGet();
            assertEquals(DataRoomAgentConfiguration.AGENT_ID, agentId);
            return userId.equals("alice-id") ? alice : bob;
        });
        AguiAgentRegistry registry = new AguiAgentRegistry();
        registry.registerFactory(DataRoomAgentConfiguration.AGENT_ID, () -> { throw new AssertionError("unbound supplier"); });
        DefaultAgentResolver resolver = new DefaultAgentResolver(registry, sessions, true);
        assertSame(alice, resolver.resolveAgent(DataRoomAgentConfiguration.AGENT_ID, "same-thread", "alice-id"));
        assertSame(bob, resolver.resolveAgent(DataRoomAgentConfiguration.AGENT_ID, "same-thread", "bob-id"));
        assertSame(alice, resolver.resolveAgent(DataRoomAgentConfiguration.AGENT_ID, "same-thread", "alice-id"));
        assertEquals(2, calls.get());
        assertEquals(2, sessions.getSessionCount());
        assertSame(alice, sessions.getSession("alice-id", "same-thread").orElseThrow().getAgent());
        assertSame(bob, sessions.getSession("bob-id", "same-thread").orElseThrow().getAgent());
        verify(tokens, times(2)).requireDeveloperUser("alice-id");
        verify(tokens).requireDeveloperUser("bob-id");
    }

    @Test
    void cachedSessionStillRechecksCallerAndServerSideMemoryCannotBeDisabled() {
        InternalMcpTokenService tokens = mock(InternalMcpTokenService.class);
        Agent agent = mock(Agent.class);
        UserBoundAguiSessionManager sessions = new UserBoundAguiSessionManager(10, 30, tokens, (userId, agentId) -> agent);
        assertSame(agent, sessions.getOrCreateAgent("alice-id", "thread", "agent", () -> null));
        doThrow(new DataRoomException("disabled", 403)).when(tokens).requireDeveloperUser("alice-id");
        assertThrows(DataRoomException.class,
                () -> sessions.getOrCreateAgent("alice-id", "thread", "agent", () -> null));
        AguiProperties properties = new AguiProperties();
        properties.setServerSideMemory(false);
        assertThrows(IllegalStateException.class,
                () -> new DataRoomAgentConfiguration().dataRoomThreadSessionManager(properties));
    }

    @Test
    void rawThreadOwnershipIsClaimedAtomicallyBeforeSharedInterruptCoordinatorCanRun() throws Exception {
        InternalMcpTokenService tokens = mock(InternalMcpTokenService.class);
        DataRoomAguiRuntimeContextResolver resolver = resolver(tokens);
        var alice = request("alice-id", "same-raw-thread");
        var bob = request("bob-id", "same-raw-thread");
        var first = CompletableFuture.supplyAsync(() -> resolveOrReject(resolver, alice));
        var second = CompletableFuture.supplyAsync(() -> resolveOrReject(resolver, bob));
        String a = first.get(5, TimeUnit.SECONDS);
        String b = second.get(5, TimeUnit.SECONDS);
        assertEquals(1, List.of(a, b).stream().filter("rejected"::equals).count());
        if (a.equals("rejected")) {
            assertEquals("bob-id", resolver.resolve(bob).getUserId());
            assertThrows(DataRoomException.class, () -> resolver.resolve(alice));
        } else {
            assertEquals("alice-id", resolver.resolve(alice).getUserId());
            assertThrows(DataRoomException.class, () -> resolver.resolve(bob));
        }
    }

    private static String resolveOrReject(DataRoomAguiRuntimeContextResolver resolver,
                                         AguiRuntimeContextRequest<MockHttpServletRequest> request) {
        try {
            return resolver.resolve(request).getUserId();
        } catch (DataRoomException rejected) {
            log.debug("Expected thread ownership rejection: {}", rejected.getCode());
            return "rejected";
        }
    }

    private static AguiRuntimeContextRequest<MockHttpServletRequest> request(String userId, String threadId) {
        MockHttpServletRequest servlet = new MockHttpServletRequest();
        servlet.setAttribute(DataRoomAguiAuthorizationInterceptor.CALLER_ATTRIBUTE,
                new InternalMcpTokenService.CallerIdentity(userId, userId, null));
        RunAgentInput input = new RunAgentInput(threadId, "run", List.of(), List.of(), List.of(), Map.of(), Map.of());
        return AguiRuntimeContextRequest.<MockHttpServletRequest>builder().input(input).nativeRequest(servlet).build();
    }

    private static DataRoomAguiRuntimeContextResolver resolver(InternalMcpTokenService tokens) {
        DataRoomAguiRuntimeContextResolver resolver = new DataRoomAguiRuntimeContextResolver();
        ReflectionTestUtils.setField(resolver, "internalMcpTokenService", tokens);
        return resolver;
    }
}
