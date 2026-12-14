package dev.bedrockkit.queue;

import java.time.LocalDateTime;

/** 队列任务快照。payload / result 保持原始 JSON 字符串，序列化方式由调用方决定。 */
public record Task(
        long id,
        String bizKey,
        String taskType,
        String payload,
        String status,
        int attempt,
        int maxAttempt,
        String leaseOwner,
        LocalDateTime leaseUntil,
        LocalDateTime nextRetryAt,
        String lastError,
        String result
) {
}
