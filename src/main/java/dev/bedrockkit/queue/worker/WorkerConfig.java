package dev.bedrockkit.queue.worker;

import java.time.Duration;

/** worker 运行参数。所有时长均有安全下限，避免误配造成忙循环或瞬间过期。 */
public final class WorkerConfig {
    public static final Duration DEFAULT_LEASE = Duration.ofSeconds(120);
    public static final Duration DEFAULT_HEARTBEAT = Duration.ofSeconds(30);
    public static final Duration DEFAULT_POLL_INTERVAL = Duration.ofMillis(500);
    public static final int DEFAULT_BATCH_SIZE = 10;

    private final Duration lease;
    private final Duration heartbeatInterval;
    private final Duration pollInterval;
    private final int batchSize;
    private final int recoverLimit;

    public WorkerConfig(Duration lease, Duration heartbeatInterval, Duration pollInterval,
                        int batchSize, int recoverLimit) {
        this.lease = lease != null && !lease.isZero() && !lease.isNegative() ? lease : DEFAULT_LEASE;
        this.heartbeatInterval = heartbeatInterval != null && !heartbeatInterval.isZero() && !heartbeatInterval.isNegative()
                ? heartbeatInterval : DEFAULT_HEARTBEAT;
        if (this.heartbeatInterval.compareTo(this.lease) >= 0) {
            throw new IllegalArgumentException("heartbeatInterval 必须小于 lease，否则租约会在心跳前过期");
        }
        this.pollInterval = pollInterval != null && !pollInterval.isNegative() ? pollInterval : DEFAULT_POLL_INTERVAL;
        this.batchSize = batchSize > 0 ? Math.min(batchSize, 100) : DEFAULT_BATCH_SIZE;
        this.recoverLimit = recoverLimit > 0 ? Math.min(recoverLimit, 1000) : 100;
    }

    public static WorkerConfig defaults() {
        return new WorkerConfig(DEFAULT_LEASE, DEFAULT_HEARTBEAT, DEFAULT_POLL_INTERVAL, DEFAULT_BATCH_SIZE, 100);
    }

    public Duration lease() {
        return lease;
    }

    public Duration heartbeatInterval() {
        return heartbeatInterval;
    }

    public Duration pollInterval() {
        return pollInterval;
    }

    public int batchSize() {
        return batchSize;
    }

    public int recoverLimit() {
        return recoverLimit;
    }
}
