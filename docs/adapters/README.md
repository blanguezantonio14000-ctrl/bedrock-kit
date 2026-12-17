# 适配示例（不进核心）

本目录说明如何把 BedrockKit 队列接入 Redis / Kafka / Elasticsearch。
核心包保持零运行时依赖：以下均为伪代码与契约说明，不提供实现、不引入依赖。

## 分工原则

- **DB 是任务状态与幂等的唯一真相源**：状态、attempt、租约、结果都在 `task_queue` 表。
- **消息中间件只做分发信号**：收到信号后调用 `store.claimBatch(...)` 领取任务，不把任务本身放进消息体。
- **消息丢失或重复都安全**：靠 `biz_key` 唯一索引与租约 CAS 保证不丢、不重跑。

## Redis 适配（延迟队列 / 定时扫描信号）

```java
// 入队成功后发布信号（信号只有 taskType，不含 payload）
long id = store.enqueue(bizKey, taskType, payload, 5);
redis.xadd("bedrock:signals", "*", "taskType", taskType, "taskId", String.valueOf(id));

// 消费者：收到信号后回 DB 领取，Redis 消息可重复
for (String type : types) {
    List<Long> ids = store.claimBatch(workerId, Duration.ofSeconds(120), 10);
    // 交给 TaskWorker 执行；执行结果写回 DB，不写 Redis
}
```

要点：Redis 只承载"有活可做"的提示；任务内容、状态、重试次数一律查 DB。
消费者必须幂等：同一信号重复消费时，`claimBatch` 领不到任务属正常情况。

## Kafka 适配（跨服务分发）

```java
// 生产者：入队后发送轻量事件
long id = store.enqueue(bizKey, taskType, payload, 5);
producer.send(new ProducerRecord<>("bedrock.tasks", bizKey,
        "{\"taskId\":" + id + ",\"taskType\":\"" + taskType + "\"}"));

// 消费者：以 bizKey 作为分区键，保证同一业务任务顺序；消费后回 DB 领取
List<Long> ids = store.claimBatch(workerId, Duration.ofSeconds(120), 10);
```

要点：消费者 offset 提交与 DB 确认没有分布式事务，必须容忍重复消费：
重复投递时 `claimBatch` 返回空是预期行为，不要因此判为失败。

## Elasticsearch 适配（任务检索，不参与状态）

```java
// succeed 后异步索引结果，供检索使用
if (store.succeed(taskId, workerId, result)) {
    esClient.index(new IndexRequest("bedrock-task-results")
            .id(String.valueOf(taskId))
            .source("taskType", type, "result", result, "finishedAt", Instant.now()));
}
```

要点：ES 是只读投影，不作为任务状态来源。ES 写入失败不影响任务已完成的事实；
需要重建索引时从 `task_queue` 表的 SUCCEEDED 记录回放。

## 多实例 nonce 存储（签名防重放）

`ServiceSigner.verifyRequest` 的 `NonceStore` 在多实例下不能各存各的：

```java
ServiceSigner.NonceStore shared = new NonceStore() {
    public boolean registerIfAbsent(String nonce, long expiresAtEpochSecond) {
        // SETNX + EXPIRE，TTL = expiresAtEpochSecond - now
        return redis.setnx("sig:nonce:" + nonce, "1");
    }
};
```

要点：Redis 不可用时必须拒绝请求（fail-closed），否则重放防护失效。
