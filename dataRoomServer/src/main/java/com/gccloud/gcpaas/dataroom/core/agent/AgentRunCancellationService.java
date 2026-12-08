package com.gccloud.gcpaas.dataroom.core.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gccloud.gcpaas.dataroom.core.entity.AgentTaskEntity;
import com.gccloud.gcpaas.dataroom.core.entity.UserEntity;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.mapper.AgentTaskMapper;
import io.agentscope.core.agent.RuntimeContext;
import lombok.extern.slf4j.Slf4j;
import io.agentscope.core.agui.event.AguiEvent;
import io.agentscope.core.agui.model.RunAgentInput;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Cancels one authenticated run subscription, independently of SSE disconnect detection. */
@Slf4j
@Service
public class AgentRunCancellationService {
    // Longer than the configured 30-minute run limit. Entries are never evicted to admit new ones.
    private static final long RETENTION_MILLIS = Duration.ofMinutes(35).toMillis();
    private static final int MAX_MARKERS = 10_000;
    private final InternalMcpTokenService tokens;
    private final AgentTaskMapper tasks;
    private final Clock clock;
    private final Object markerLock = new Object();
    private final Object[] taskLocks = new Object[128];
    private final Map<TaskKey, RunHandle> active = new ConcurrentHashMap<>();
    private final Map<RunKey, Long> stopped = new ConcurrentHashMap<>();
    private final Map<TaskKey, Long> deleted = new ConcurrentHashMap<>();

    @Autowired
    public AgentRunCancellationService(InternalMcpTokenService tokens, AgentTaskMapper tasks) {
        this(tokens, tasks, Clock.systemUTC());
    }

    AgentRunCancellationService(InternalMcpTokenService tokens, AgentTaskMapper tasks, Clock clock) {
        this.tokens = tokens;
        this.tasks = tasks;
        this.clock = clock;
        for (int i = 0; i < taskLocks.length; i++) taskLocks[i] = new Object();
    }

    /** Called after AG-UI resolved the trusted user, immediately before subscribing to the agent. */
    public Flux<AguiEvent> bind(RunAgentInput input, RuntimeContext context,
                                Supplier<Flux<AguiEvent>> source) {
        return Flux.defer(() -> {
            String userId = context == null ? null : context.getUserId();
            requireIdentifier(userId, "userId");
            if (input == null) throw new DataRoomException("缺少智能体运行参数", 400);
            requireIdentifier(input.getThreadId(), "threadId");
            requireIdentifier(input.getRunId(), "runId");
            UserEntity user = tokens.requireDeveloperUser(userId);
            TaskKey task = new TaskKey(userId, input.getThreadId());
            RunKey key = new RunKey(task, input.getRunId());
            RunHandle handle;
            synchronized (taskLock(task)) {
                cleanMarkers();
                if (deleted.containsKey(task) || stopped.containsKey(key)) return Flux.empty();
                // Use the server-reloaded account; an async worker has no trustworthy Shiro ThreadLocal.
                AgentTaskEntity owned = tasks.selectOne(new LambdaQueryWrapper<AgentTaskEntity>()
                        .eq(AgentTaskEntity::getThreadId, task.threadId())
                        .eq(AgentTaskEntity::getCreateUser, user.getAccount()).last("limit 1"));
                if (owned == null) throw new DataRoomException("任务不存在或不属于当前用户", 404);
                if (active.containsKey(task)) throw new DataRoomException("当前任务已有正在执行的运行", 409);
                handle = new RunHandle(key);
                active.put(task, handle);
            }
            // The other publisher is subscribed first. A stop between registration and subscription
            // therefore prevents source.get() from running at all, including its first model request.
            return Flux.defer(source).takeUntilOther(handle.cancel.asMono())
                    .doOnComplete(() -> finish(task, handle))
                    .doOnError(error -> finish(task, handle))
                    .doFinally(signal -> finish(task, handle));
        });
    }

    /** Caller must first verify the current principal and ownership of the persisted task. */
    public void stop(String userId, String threadId, String runId) {
        requireIdentifier(userId, "userId");
        requireIdentifier(threadId, "threadId");
        requireIdentifier(runId, "runId");
        TaskKey task = new TaskKey(userId, threadId);
        RunKey key = new RunKey(task, runId);
        synchronized (taskLock(task)) {
            putMarker(stopped, key);
            RunHandle handle = active.get(task);
            if (handle != null && handle.key.equals(key)) handle.cancel();
        }
    }

    /** Serialize the ownership check/register window with cancellation and the actual DB deletion. */
    public void cancelBeforeDelete(String userId, String threadId, Runnable deleteRecord) {
        requireIdentifier(userId, "userId");
        requireIdentifier(threadId, "threadId");
        TaskKey task = new TaskKey(userId, threadId);
        synchronized (taskLock(task)) {
            RunHandle handle = active.get(task);
            if (handle != null) putMarker(stopped, handle.key);
            long marker = putMarker(deleted, task);
            if (handle != null) handle.cancel();
            try { deleteRecord.run(); }
            catch (RuntimeException | Error failure) {
                log.debug("Agent task deletion failed after cancellation ({})", failure.getClass().getSimpleName());
                // Cancellation is retained, but a failed DB delete must not lock the surviving task.
                deleted.remove(task, marker);
                throw failure;
            }
        }
    }

    private void finish(TaskKey task, RunHandle handle) {
        synchronized (taskLock(task)) { active.remove(task, handle); }
    }

    private Object taskLock(TaskKey task) {
        return taskLocks[Math.floorMod(task.hashCode(), taskLocks.length)];
    }

    private <K> long putMarker(Map<K, Long> markers, K key) {
        synchronized (markerLock) {
            cleanMarkers();
            if (!markers.containsKey(key) && stopped.size() + deleted.size() >= MAX_MARKERS)
                throw new DataRoomException("智能体停止记录容量已满，请稍后重试", 503);
            long expires = clock.millis() + RETENTION_MILLIS;
            markers.put(key, expires);
            return expires;
        }
    }

    private void cleanMarkers() {
        long now = clock.millis();
        stopped.forEach((key, expiry) -> { if (expiry <= now) stopped.remove(key, expiry); });
        deleted.forEach((key, expiry) -> { if (expiry <= now) deleted.remove(key, expiry); });
    }

    private static void requireIdentifier(String value, String name) {
        if (StringUtils.isBlank(value) || value.length() > 100 || !value.equals(value.trim()))
            throw new DataRoomException(name + "长度必须为 1—100 个字符且不能带首尾空格", 400);
    }

    private record TaskKey(String userId, String threadId) {}
    private record RunKey(TaskKey task, String runId) {}
    private static final class RunHandle {
        private final RunKey key;
        private final Sinks.Empty<Void> cancel = Sinks.empty();
        RunHandle(RunKey key) { this.key = key; }
        synchronized void cancel() {
            Sinks.EmitResult result = cancel.tryEmitEmpty();
            if (result != Sinks.EmitResult.OK && result != Sinks.EmitResult.FAIL_TERMINATED)
                throw new DataRoomException("停止智能体运行失败，请重试", 503);
        }
    }
}
