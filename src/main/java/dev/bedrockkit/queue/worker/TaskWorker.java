package dev.bedrockkit.queue.worker;

import dev.bedrockkit.queue.Task;
import dev.bedrockkit.queue.TaskQueuePolicy;
import dev.bedrockkit.queue.TaskQueueStore;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 任务执行框架：领取 → 心跳续租 → 执行 → 确认，并处理租约失效、取消、失败与死信重放。
 *
 * <p>只依赖 JDK。调用方可手动驱动 {@link #runOnce()}，或用 {@link #start()} 启动后台循环。
 * 心跳使用独立的单线程调度器：租约失效时停止续租，执行结果由 store 的返回值裁决。</p>
 *
 * <p>确认语义：{@code succeed}/{@code fail} 返回 false 表示租约已失效（任务被回收或取消），
 * handler 的副作用可能已发生但结果未提交，调用方应自行保证业务幂等。</p>
 */
public final class TaskWorker implements AutoCloseable {

    private final TaskQueueStore store;
    private final String workerId;
    private final TaskHandler handler;
    private final WorkerConfig config;
    private final ScheduledExecutorService heartbeatScheduler;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean processing = new AtomicBoolean(false);
    private volatile Thread loopThread;

    public TaskWorker(TaskQueueStore store, String workerId, TaskHandler handler, WorkerConfig config) {
        this.store = Objects.requireNonNull(store, "store");
        if (workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("workerId 不可为空");
        }
        this.workerId = workerId;
        this.handler = Objects.requireNonNull(handler, "handler");
        this.config = config == null ? WorkerConfig.defaults() : config;
        this.heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "bedrock-worker-heartbeat-" + workerId);
            t.setDaemon(true);
            return t;
        });
    }

    /** 处理一轮：先回收过期租约，再批量领取并逐个执行。返回本轮成功确认的任务数。 */
    public int runOnce() {
        store.recoverExpired(config.recoverLimit());
        List<Long> ids = store.claimBatch(workerId, config.lease(), config.batchSize());
        int confirmed = 0;
        for (long id : ids) {
            if (!running.get() && loopThread != null) {
                break;
            }
            Task task = store.getForOwner(id, workerId);
            if (task == null) {
                continue;
            }
            if (confirm(task)) {
                confirmed++;
            }
        }
        return confirmed;
    }

    /** 启动后台循环，直到 {@link #stop()} 被调用。 */
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        loopThread = new Thread(() -> {
            while (running.get()) {
                try {
                    runOnce();
                    Thread.sleep(config.pollInterval().toMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (RuntimeException e) {
                    // 单轮失败不终止 worker：下一轮重试，异常由调用方的 observer 或日志接管
                }
            }
        }, "bedrock-worker-" + workerId);
        loopThread.setDaemon(true);
        loopThread.start();
    }

    /** 停止后台循环；正在执行的任务本轮结束后不再领取新任务。 */
    public void stop() {
        running.set(false);
        if (loopThread != null) {
            loopThread.interrupt();
        }
    }

    /** 手动执行单个任务（按 id 领取并确认），用于重放或补偿。 */
    public boolean runTask(long taskId) {
        Task task = store.get(taskId);
        if (task == null) {
            return false;
        }
        if (TaskQueuePolicy.DEAD.equals(task.status())) {
            store.retryDead(taskId);
            task = store.get(taskId);
        }
        if (task == null || !TaskQueuePolicy.PENDING.equals(task.status())) {
            return false;
        }
        boolean claimed;
        if (task.leaseOwner() != null && workerId.equals(task.leaseOwner())) {
            claimed = store.renewLease(taskId, workerId, config.lease());
        } else {
            Long got = store.claimOne(workerId, config.lease(), 1);
            claimed = got != null && got == taskId;
        }
        if (!claimed) {
            return false;
        }
        return confirm(store.getForOwner(taskId, workerId));
    }

    private boolean confirm(Task task) {
        if (task == null) {
            return false;
        }
        if (TaskQueuePolicy.CANCELLED.equals(task.status())) {
            return false;
        }
        final long taskId = task.id();
        final AtomicBoolean valid = new AtomicBoolean(true);
        var heartbeat = heartbeatScheduler.scheduleAtFixedRate(() -> {
            if (!valid.get() || !store.renewLease(taskId, workerId, config.lease())) {
                valid.set(false);
            }
        }, config.heartbeatInterval().toMillis(), config.heartbeatInterval().toMillis(), TimeUnit.MILLISECONDS);

        boolean committed = false;
        try {
            String result = handler.handle(task);
            if (TaskQueuePolicy.CANCELLED.equals(statusOf(taskId))) {
                return false;
            }
            committed = store.succeed(taskId, workerId, result);
            return committed;
        } catch (Exception e) {
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            store.fail(taskId, workerId, reason);
            return false;
        } finally {
            valid.set(false);
            heartbeat.cancel(false);
        }
    }

    private String statusOf(long taskId) {
        Task current = store.get(taskId);
        return current == null ? TaskQueuePolicy.CANCELLED : current.status();
    }

    @Override
    public void close() {
        stop();
        heartbeatScheduler.shutdownNow();
    }
}
