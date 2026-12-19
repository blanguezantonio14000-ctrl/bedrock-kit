# API 速查

## Java（Java 17+，零运行时依赖）

| 组件 | 包 | 主要方法 |
| --- | --- | --- |
| 脱敏器 | `dev.bedrockkit.mask.SensitiveMasker` | `redact(text)`、`maskName`、`maskPhone`、`maskEmail`、`containsSensitive` |
| 服务签名 | `dev.bedrockkit.sign.ServiceSigner` | `signRequest(...)`、`verifyRequest(...)`、`NonceStores.inMemory()`、`nowTs()`、`newNonce()` |
| 文本相似度 | `dev.bedrockkit.similarity.AnswerSimilarity` | `of(a,b)`、`findSuspects(list,threshold)`、`Pair(i,j,similarity)` |
| 脱敏器（可配置） | `dev.bedrockkit.mask.Masker` | `redact`、`containsSensitive`、`withRule`、`Masker.defaultRules()` |
| 队列策略 | `dev.bedrockkit.queue.TaskQueuePolicy` | `backoffSeconds`、`nextRetryAt`、`isClaimable`、`shouldDeadLetter`、`safeError` |
| 队列存储 | `dev.bedrockkit.queue.JdbcTaskQueueStore` | `enqueue`、`claimOne`、`claimBatch`、`renewLease`、`list`、`recoverExpired`、`get`、`getForOwner`、`succeed`、`fail`、`cancel`、`retryDead` |
| 可观测性 | `dev.bedrockkit.queue.QueueObserver` | `onEnqueue`、`onClaim`、`onSucceed`、`onFail`、`onRecover`、`onCancel`、`onRetryDead` |
| worker 框架 | `dev.bedrockkit.queue.worker.TaskWorker` | `runOnce`、`start`、`stop`、`runTask`；配置 `WorkerConfig`，处理器 `TaskHandler` |

### 服务签名用法（推荐）

```java
String ts = ServiceSigner.nowTs();
String nonce = ServiceSigner.newNonce();
String body = "{\"amount\":10}";
// query 为原始查询串（不含 ?），无则传 null；body 为原始请求体
String sig = ServiceSigner.signRequest(secret, "POST", "/api/v1/items", "a=1", body, ts, nonce);
// 请求头：X-Sig-Ts / X-Sig-Nonce / X-Sig

// 校验方持有共享 nonce 存储（多实例用 Redis 实现 NonceStore）
ServiceSigner.NonceStore nonces = ServiceSigner.NonceStores.inMemory();
boolean ok = ServiceSigner.verifyRequest(secret, "POST", "/api/v1/items", "a=1", body,
        ts, nonce, sig, ServiceSigner.DEFAULT_MAX_AGE_SECONDS, nonces);
```

`verifyRequest` 内置 ±时间窗校验与 nonce 去重：签名通过后同一 nonce 第二次校验返回 false。
旧的 `sign(...)`/`verify(...)` 已标注弃用：不覆盖 query/body、也不校验时间窗与 nonce，仅保留既有调用方兼容。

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
            boolean committed = store.succeed(claimed, "worker-1", "{\"ok\":true}");
            // committed=false 表示租约已失效：结果未写入，停止后续副作用
        } catch (Exception e) {
            store.fail(claimed, "worker-1", e.getMessage());
        }
    }
}
// 需要定期调用，回收租约过期的 RUNNING 任务
store.recoverExpired(100);
```

`succeed`/`fail` 返回 boolean：false 表示任务已被回收或不属于该 worker，未做任何写入。
`recoverExpired` 回收时 attempt 递增，达到 maxAttempt 转 DEAD，避免反复超时无限重跑。
租约与重试判定统一取数据库时钟 `CURRENT_TIMESTAMP`，不依赖应用机器时钟。

先执行 `src/main/resources/db/task_queue_mysql.sql` 建表。`workerId` 必须全局唯一，否则租约失去意义。

### 测试

- `mvn test`：JUnit 5 单元测试 + H2 MySQL 兼容模式集成测试（覆盖队列 SQL、签名防重放）。
- `bash scripts/run-tests.sh`（或 `scripts\run-tests.bat`）：纯 JDK 零依赖自检，不需要下载依赖。
- 有 Docker 时 `mvn test` 自动用 Testcontainers 启动 MySQL 8 跑真实库集成测试，无 Docker 自动跳过。
- 用本机已有 MySQL：设 `BEDROCK_DB_URL`、`BEDROCK_DB_USER`、`BEDROCK_DB_PASSWORD` 后再执行 `mvn test`。

## TypeScript（Node 20+，零运行时依赖）

```ts
import { isAbnormalZoom, dedupeBurst, overallSeverity } from 'bedrock-proctor-core';

isAbnormalZoom(1.3);          // true
overallSeverity(events);      // 'LOW' | 'MID' | 'HIGH'
dedupeBurst(events, 1000);    // 同类型 1 秒内合并
```

发布物为编译后的 `dist/index.js` 与 `dist/index.d.ts`，不再要求 Node 22.6 实验性 flag。
`deviceFingerprint()` 使用 FNV-1a 双散列模拟，用于无 crypto 环境的确定性降级。
高安全场景改用 `cryptoSubtleFingerprint(features)`（Web Crypto SHA-256，返回 64 位 hex），
或用 `deviceFingerprintWith(features, hash)` 注入自有摘要函数。

### 适配示例

Redis / Kafka / Elasticsearch 的用法与边界见 `docs/adapters/README.md`：
DB 是任务状态唯一真相源，消息中间件只做分发信号，适配代码不进入核心包。
