package dev.bedrockkit.queue;

import java.time.Duration;

/**
 * DB 任务队列存储接口。
 *
 * <p>三件套：bizKey 唯一索引保证幂等入队；lease_owner + lease_until 保证同一任务同时只有一个 worker 执行；
 * 失败按 attempt 指数退避，超过 maxAttempt 转 DEAD。DB 是任务状态的唯一真相源，消息队列只做分发信号。</p>
 */
public interface TaskQueueStore {

    /** 幂等入队：同 bizKey 重复调用返回已存在任务的 id，新建返回新 id。 */
    long enqueue(String bizKey, String taskType, String payload, int maxAttempt);

    /** 领取一个可执行任务并返回 id；无可领取任务返回 null。 */
    Long claimOne(String workerId, Duration lease, int limit);

    /** 回收租约过期的 RUNNING 任务，打回 PENDING。返回回收条数。 */
    int recoverExpired(int limit);

    /** 按 id 读取任务；不存在返回 null。 */
    Task get(long taskId);

    /** 按 id + owner 读取任务，确认仍在该 worker 租约内；否则返回 null。 */
    Task getForOwner(long taskId, String workerId);

    /** 执行成功：写结果、清租约。 */
    void succeed(long taskId, String workerId, String result);

    /** 执行失败：attempt+1、指数退避；超过上限转 DEAD。 */
    void fail(long taskId, String workerId, String error);
}
