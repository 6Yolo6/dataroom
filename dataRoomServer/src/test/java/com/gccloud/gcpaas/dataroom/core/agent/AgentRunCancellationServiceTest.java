package com.gccloud.gcpaas.dataroom.core.agent;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.gccloud.gcpaas.dataroom.core.entity.AgentTaskEntity;
import com.gccloud.gcpaas.dataroom.core.entity.UserEntity;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.mapper.AgentTaskMapper;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.agui.adapter.AguiAdapterConfig;
import io.agentscope.core.agui.adapter.AguiAgentAdapter;
import io.agentscope.core.agui.event.AguiEvent;
import io.agentscope.core.agui.model.RunAgentInput;
import io.agentscope.core.agui.processor.AgentResolver;
import io.agentscope.core.agui.processor.AguiRequestProcessor;
import io.agentscope.core.agui.runtime.AguiRuntimeContextRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentRunCancellationServiceTest {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AgentRunCancellationServiceTest.class);
    private InternalMcpTokenService tokens;
    private AgentTaskMapper tasks;
    private AgentRunCancellationService runs;
    private final RuntimeContext alice = RuntimeContext.builder().userId("alice-id").build();

    @BeforeEach void setUp() {
        tokens = mock(InternalMcpTokenService.class);
        tasks = mock(AgentTaskMapper.class);
        UserEntity user = new UserEntity(); user.setId("alice-id"); user.setAccount("alice");
        when(tokens.requireDeveloperUser("alice-id")).thenReturn(user);
        when(tasks.selectOne(any(Wrapper.class))).thenReturn(new AgentTaskEntity());
        runs = new AgentRunCancellationService(tokens, tasks);
    }

    @Test void productionConstructorAndAdapterFactoryWireInSpringWithoutAmbiguousConstructors() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().registerSingleton("internalMcpTokenService", tokens);
            context.getBeanFactory().registerSingleton("agentTaskMapper", tasks);
            context.register(AgentRunCancellationService.class, DataRoomAguiCancellationConfiguration.class);
            context.refresh();
            assertNotNull(context.getBean(AgentRunCancellationService.class));
            assertNotNull(context.getBean(io.agentscope.core.agui.adapter.AguiAgentAdapterFactory.class));
        }
    }

    @Test void exactStopCancelsSilentUpstreamWithoutWaitingForAnotherEvent() {
        AtomicBoolean cancelled = new AtomicBoolean(); AtomicInteger completed = new AtomicInteger();
        runs.bind(input("thread", "run-a"), alice,
                () -> Flux.<AguiEvent>never().doOnCancel(() -> cancelled.set(true)))
                .subscribe(event -> {}, error -> fail(error), completed::incrementAndGet);
        runs.stop("alice-id", "thread", "run-a");
        assertTrue(cancelled.get()); assertEquals(1, completed.get());
        runs.stop("alice-id", "thread", "run-a");
        assertEquals(1, completed.get());
    }

    @Test void stopBeforeRegistrationPreventsModelSubscriptionAndIsRunSpecific() {
        runs.stop("alice-id", "thread", "old");
        AtomicInteger starts = new AtomicInteger();
        assertTrue(runs.bind(input("thread", "old"), alice,
                () -> { starts.incrementAndGet(); return Flux.never(); }).collectList().block().isEmpty());
        AtomicBoolean nextCancelled = new AtomicBoolean();
        Disposable next = runs.bind(input("thread", "new"), alice,
                () -> { starts.incrementAndGet(); return Flux.<AguiEvent>never().doOnCancel(() -> nextCancelled.set(true)); }).subscribe();
        runs.stop("alice-id", "thread", "old");
        assertEquals(1, starts.get()); assertFalse(nextCancelled.get());
        runs.stop("alice-id", "thread", "new"); assertTrue(nextCancelled.get()); next.dispose();
    }

    @Test void stopBetweenRegistrationAndSourceSubscriptionClosesTheNewSubscription() throws Exception {
        CountDownLatch entered = new CountDownLatch(1); CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean cancelled = new AtomicBoolean();
        CompletableFuture<Disposable> subscription = CompletableFuture.supplyAsync(() -> runs.bind(input("thread", "run"), alice, () -> {
            entered.countDown();
            try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
            catch (InterruptedException e) {
                log.debug("Cancellation race fixture interrupted ({})", e.getClass().getSimpleName());
                Thread.currentThread().interrupt(); throw new AssertionError(e);
            }
            return Flux.<AguiEvent>never().doOnCancel(() -> cancelled.set(true));
        }).subscribe());
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        runs.stop("alice-id", "thread", "run"); release.countDown();
        subscription.get(5, TimeUnit.SECONDS).dispose(); assertTrue(cancelled.get());
    }

    @Test void differentTasksRemainIndependentAndOldHandleCleanupCannotRemoveNewRun() {
        AtomicBoolean firstCancelled = new AtomicBoolean(), secondCancelled = new AtomicBoolean(), nextCancelled = new AtomicBoolean();
        runs.bind(input("one", "old"), alice, () -> Flux.<AguiEvent>never().doOnCancel(() -> firstCancelled.set(true)))
                .subscribe(event -> {}, error -> fail(error), () -> runs.bind(input("one", "new"), alice,
                        () -> Flux.<AguiEvent>never().doOnCancel(() -> nextCancelled.set(true))).subscribe());
        runs.bind(input("two", "other"), alice, () -> Flux.<AguiEvent>never().doOnCancel(() -> secondCancelled.set(true))).subscribe();
        runs.stop("alice-id", "one", "old"); assertTrue(firstCancelled.get()); assertFalse(secondCancelled.get());
        runs.stop("alice-id", "one", "new"); assertTrue(nextCancelled.get()); assertFalse(secondCancelled.get());
        runs.stop("alice-id", "two", "other"); assertTrue(secondCancelled.get());
    }

    @Test void deleteCancelsBeforeDatabaseRemovalAndBlocksLateRegistration() {
        AtomicBoolean cancelled = new AtomicBoolean();
        runs.bind(input("thread", "run"), alice,
                () -> Flux.<AguiEvent>never().doOnCancel(() -> cancelled.set(true))).subscribe();
        runs.cancelBeforeDelete("alice-id", "thread", () -> assertTrue(cancelled.get()));
        AtomicBoolean started = new AtomicBoolean();
        assertTrue(runs.bind(input("thread", "late"), alice,
                () -> { started.set(true); return Flux.never(); }).collectList().block().isEmpty());
        assertFalse(started.get());
    }

    @Test void deleteBeforeRegistrationAndFailedDeleteDoNotStartOldRunOrLockSurvivingTask() {
        runs.cancelBeforeDelete("alice-id", "deleted", () -> {});
        assertTrue(runs.bind(input("deleted", "late"), alice, () -> { throw new AssertionError("started"); }).collectList().block().isEmpty());
        assertThrows(IllegalStateException.class, () -> runs.cancelBeforeDelete("alice-id", "alive", () -> { throw new IllegalStateException("db failed"); }));
        assertEquals(1, runs.bind(input("alive", "new"), alice,
                () -> Flux.just(new AguiEvent.RunFinished("alive", "new"))).collectList().block().size());
    }

    @Test void missingTaskOrDisabledUserFailsBeforeSourceCanRun() {
        when(tasks.selectOne(any(Wrapper.class))).thenReturn(null);
        assertThrows(DataRoomException.class, () -> runs.bind(input("unknown", "run"), alice,
                () -> { throw new AssertionError("started"); }).blockLast());
        doThrow(new DataRoomException("disabled", 403)).when(tokens).requireDeveloperUser("alice-id");
        assertThrows(DataRoomException.class, () -> runs.bind(input("unknown", "run"), alice,
                () -> { throw new AssertionError("started"); }).blockLast());
    }

    @Test void taskOwnershipUsesServerReloadedAccountAndIdentifiersAreValidated() {
        runs.bind(input("thread", "run"), alice, Flux::empty).blockLast();
        verify(tasks).selectOne(argThat((Wrapper<AgentTaskEntity> wrapper) -> wrapper.getCustomSqlSegment().contains("create_user")));
        assertThrows(DataRoomException.class, () -> runs.stop("alice-id", "thread", " "));
        assertThrows(DataRoomException.class, () -> runs.stop("alice-id", "thread", "x".repeat(101)));
        assertThrows(DataRoomException.class, () -> runs.bind(input("thread", "run"), null, Flux::empty).blockLast());
    }

    @Test void markerCapacityRejectsWithoutEvictingAndExpiresAfterThirtyFiveMinutes() {
        MutableClock clock = new MutableClock(); runs = new AgentRunCancellationService(tokens, tasks, clock);
        for (int i = 0; i < 10_000; i++) runs.stop("alice-id", "thread", "run-" + i);
        assertThrows(DataRoomException.class, () -> runs.stop("alice-id", "thread", "extra"));
        assertTrue(runs.bind(input("thread", "run-0"), alice, () -> { throw new AssertionError("evicted"); }).collectList().block().isEmpty());
        clock.now += Duration.ofMinutes(34).toMillis();
        assertTrue(runs.bind(input("thread", "run-0"), alice, () -> { throw new AssertionError("expired too early"); }).collectList().block().isEmpty());
        clock.now += Duration.ofMinutes(2).toMillis();
        runs.stop("alice-id", "thread", "extra");
        assertEquals(1, runs.bind(input("thread", "run-0"), alice,
                () -> Flux.just(new AguiEvent.RunFinished("thread", "run-0"))).collectList().block().size());
    }

    @Test void processorCancellationReleasesSdkActiveMarkerForTheNextRun() {
        Agent agent = mock(Agent.class);
        AgentResolver resolver = mock(AgentResolver.class);
        when(resolver.resolveAgent(any(), any(), any())).thenReturn(agent);
        AtomicInteger starts = new AtomicInteger();
        AguiRequestProcessor processor = AguiRequestProcessor.builder().agentResolver(resolver)
                .runtimeContextResolver(request -> alice)
                .adapterFactory((resolved, config) -> new AguiAgentAdapter(resolved, config) {
                    @Override public Flux<AguiEvent> run(RunAgentInput input, RuntimeContext context) {
                        return runs.bind(input, context, () -> { starts.incrementAndGet(); return Flux.never(); });
                    }
                }).config(AguiAdapterConfig.defaultConfig()).build();
        processor.process(request("old")).events().subscribe();
        runs.stop("alice-id", "thread", "old");
        Disposable next = processor.process(request("new")).events().subscribe();
        assertEquals(2, starts.get()); runs.stop("alice-id", "thread", "new"); next.dispose();
    }

    private static RunAgentInput input(String threadId, String runId) {
        return new RunAgentInput(threadId, runId, List.of(), List.of(), List.of(), Map.of(), Map.of());
    }
    private static AguiRuntimeContextRequest<?> request(String runId) {
        return AguiRuntimeContextRequest.builder().input(input("thread", runId)).build();
    }
    private static final class MutableClock extends Clock {
        private long now;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now); }
        @Override public long millis() { return now; }
    }
}
