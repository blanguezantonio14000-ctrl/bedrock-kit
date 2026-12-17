package dev.bedrockkit.queue;

import java.time.LocalDateTime;

/**
 * DB 任务队列的纯函数策略层：状态常量、指数退避、租约判定、死信判定、错误截断。
 *
 * <p>零依赖、确定性，可独立单测。存储层（{@link JdbcTaskQueueStore}）只负责 SQL，
 * 所有判定规则集中在这里，便于在不同存储实现间保持行为一致。</p>
 */
public final class TaskQueuePolicy {

    public static final String PENDING = "PENDING";
    public static final String RUNNING = "RUNNING";
    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String DEAD = "DEAD";
    public static final String CANCELLED = "CANCELLED";

    public static final int DEFAULT_LEASE_SECONDS = 120;
    public static final int DEFAULT_BACKOFF_CAP_SECONDS = 300;
    public static final int DEFAULT_MAX_ATTEMPT = 5;
    public static final int MAX_ERROR_LENGTH = 500;

    private TaskQueuePolicy() {
    }

    /**
     * 指数退避秒数：attempt=1 → 1s，2 → 2s，3 → 4s …，上限 capSeconds。
     * attempt<=0 返回 0，表示立即可重试。
     */
    public static long backoffSeconds(int attempt, int capSeconds) {
        if (attempt <= 0) {
            return 0L;
        }
        int shift = Math.min(attempt - 1, 30);
        long raw = 1L << shift;
        return Math.min(Math.max(capSeconds, 0), raw);
    }

    /** 下一次可领取时间 = now + backoffSeconds(attempt, cap)。 */
    public static LocalDateTime nextRetryAt(int attempt, LocalDateTime now, int capSeconds) {
        return now.plusSeconds(backoffSeconds(attempt, capSeconds));
    }

    /** 下一次尝试次数是否已达到最大次数（达到即进死信）。 */
    public static boolean shouldDeadLetter(int nextAttempt, int maxAttempt) {
        return maxAttempt > 0 && nextAttempt >= maxAttempt;
    }

    /** 租约是否已过期。leaseUntil 为空视为未占用，不算过期。 */
    public static boolean isLeaseExpired(LocalDateTime leaseUntil, LocalDateTime now) {
        return leaseUntil != null && leaseUntil.isBefore(now);
    }

    /** 是否可被领取：等待时间已到，且租约为空或已过期。 */
    public static boolean isClaimable(String status, LocalDateTime nextRetryAt,
                                      LocalDateTime leaseUntil, LocalDateTime now) {
        return PENDING.equals(status)
                && nextRetryAt != null
                && !nextRetryAt.isAfter(now)
                && (leaseUntil == null || !leaseUntil.isAfter(now));
    }

    /** 失败原因截断，避免超长文本撑爆字段。 */
    public static String safeError(String error) {
        if (error == null || error.isEmpty()) {
            return "unknown";
        }
        return error.substring(0, Math.min(error.length(), MAX_ERROR_LENGTH));
    }
}
