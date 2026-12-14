# API 速查

## Java（Java 17+，零运行时依赖）

| 组件 | 包 | 主要方法 |
| --- | --- | --- |
| 脱敏器 | `dev.bedrockkit.mask.SensitiveMasker` | `redact(text)`、`maskName`、`maskPhone`、`maskEmail`、`containsSensitive` |
| 服务签名 | `dev.bedrockkit.sign.ServiceSigner` | `sign(secret,method,path,ts,nonce)`、`verify(...)`、`nowTs()`、`newNonce()` |
| 文本相似度 | `dev.bedrockkit.similarity.AnswerSimilarity` | `of(a,b)`、`findSuspects(list,threshold)`、`Pair(i,j,similarity)` |
| 队列策略 | `dev.bedrockkit.queue.TaskQueuePolicy` | `backoffSeconds`、`nextRetryAt`、`isClaimable`、`shouldDeadLetter`、`safeError` |
| 队列存储 | `dev.bedrockkit.queue.JdbcTaskQueueStore` | `enqueue`、`claimOne`、`recoverExpired`、`get`、`getForOwner`、`succeed`、`fail` |

### 服务签名用法

```java
String ts = ServiceSigner.nowTs();
String nonce = ServiceSigner.newNonce();
String sig = ServiceSigner.sign(secret, "GET", "/api/v1/items", ts, nonce);
// 请求头：X-Sig-Ts / X-Sig-Nonce / X-Sig
```

校验方必须自行限制时间窗（建议 ±5 分钟）并存储已使用的 nonce，否则签名无法防重放。

### 任务队列用法

```java
TaskQueueStore store = new JdbcTaskQueueStore(dataSource); // 默认表名 task_queue
long id = store.enqueue("ORDER:1001", "CHARGE", "{\"orderId\":1001}", 5);
Long claimed = store.claimOne("worker-1", Duration.ofSeconds(120), 10);
if (claimed != null) {
    Task task = store.getForOwner(claimed, "worker-1");
    if (task != null) {
        try {
            // 执行 task.payload()，用调用方自己的 JSON 库反序列化
            store.succeed(claimed, "worker-1", "{\"ok\":true}");
        } catch (Exception e) {
            store.fail(claimed, "worker-1", e.getMessage());
        }
    }
}
```

先执行 `src/main/resources/db/task_queue_mysql.sql` 建表。`workerId` 必须全局唯一，否则租约失去意义。

## TypeScript（Node 22.6+，零运行时依赖）

```ts
import { isAbnormalZoom, dedupeBurst, overallSeverity } from 'bedrock-proctor-core';

isAbnormalZoom(1.3);          // true
overallSeverity(events);      // 'LOW' | 'MID' | 'HIGH'
dedupeBurst(events, 1000);    // 同类型 1 秒内合并
```

`deviceFingerprint()` 使用 FNV-1a 双散列模拟，用于无 crypto 环境的确定性降级；
浏览器生产环境建议改用 `crypto.subtle.digest('SHA-256', ...)` 生成摘要。
