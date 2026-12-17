package dev.bedrockkit.queue;

/**
 * 队列可观测性钩子：所有方法默认空实现，调用方按需覆盖。
 *
 * <p>本接口不引入任何指标框架依赖。需要接入 Micrometer / Prometheus 时在实现类内桥接。</p>
 */
public interface QueueObserver {

    QueueObserver NOOP = new QueueObserver() {
    };

    default void onEnqueue(long taskId, String taskType, boolean created) {
    }

    default void onClaim(long taskId, String workerId, boolean claimed) {
    }

    default void onSucceed(long taskId, boolean committed) {
    }

    default void onFail(long taskId, boolean committed, String reason) {
    }

    default void onRecover(long taskId, boolean deadLettered) {
    }

    default void onCancel(long taskId, boolean cancelled) {
    }

    default void onRetryDead(long taskId, boolean retried) {
    }
}
