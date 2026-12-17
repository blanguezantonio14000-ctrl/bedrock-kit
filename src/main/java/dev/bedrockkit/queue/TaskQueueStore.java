package dev.bedrockkit.queue;

import java.time.Duration;
import java.util.List;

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

    /** 批量领取：最多 count 个任务 id，按数据库顺序；无可领取任务返回空列表。 */
    List<Long> claimBatch(String workerId, Duration lease, int count);

    /**
     * 心跳续租：仅当任务仍属于该 worker 且处于 RUNNING、租约未过期时生效。
     *
     * @return true 表示租约已延长；false 表示租约已失效，调用方应停止处理。
     */
    boolean renewLease(long taskId, String workerId, Duration lease);

    /** 条件查询任务：status / taskType 为 null 表示不过滤，最多返回 limit 条。 */
    List<Task> list(String status, String taskType, int limit);

    /** 回收租约过期的 RUNNING 任务，打回 PENDING。返回回收条数。 */
    int recoverExpired(int limit);

    /** 按 id 读取任务；不存在返回 null。 */
    Task get(long taskId);

    /** 按 id + owner 读取任务，确认仍在该 worker 租约内；否则返回 null。 */
    Task getForOwner(long taskId, String workerId);

    /**
     * 执行成功：写结果、清租约。
     *
     * @return true 表示本次写入生效；false 表示租约已失效（任务被回收或已被其他 worker 领取），
     *         调用方不得把该结果当作已提交，应停止后续副作用或重新领取确认。
     */
    boolean succeed(long taskId, String workerId, String result);

    /**
     * 执行失败：attempt+1、指数退避；超过上限转 DEAD。
     *
     * @return true 表示失败状态已写入；false 表示租约已失效、未做任何写入。
     */
    boolean fail(long taskId, String workerId, String error);

    /** 取消任务：PENDING 或 RUNNING 可取消，写 CANCELLED 与原因，清租约。 */
    boolean cancel(long taskId, String reason);

    /** 死信重放：把 DEAD 任务重置为 PENDING，attempt 归零，可再次领取。 */
    boolean retryDead(long taskId);
}
