# 变更记录

本文件遵循语义化版本。格式基于 Keep a Changelog。

## [0.1.0] - 2026-12-17

### 安全性修复（P0）

- `ServiceSigner` 新增 `signRequest` / `verifyRequest`：query（原始查询串）与 body 的 SHA-256 纳入签名，修复查询参数与请求体可被篡改的问题。
- `verifyRequest` 内置 ±时间窗校验与 nonce 去重接口 `NonceStore`，提供内存默认实现；修复签名可重放问题。
- 旧 `sign` / `verify` 保留兼容并标注弃用：不覆盖 query/body、不校验时间窗与 nonce。

### 队列正确性修复（P0）

- `TaskQueueStore.succeed` / `fail` 返回 `boolean`，租约失效时返回 false 且不做写入；调用方可感知结果未提交。
- `recoverExpired` 回收租约过期任务时递增 `attempt`，达到 `maxAttempt` 转 `DEAD`，修复反复超时永不进死信的问题。
- 租约与重试判定统一取数据库时钟 `SELECT CURRENT_TIMESTAMP`，消除多实例时钟漂移影响。

### 工程化（P0）

- `pom.xml` 加入 JUnit 5、H2（test scope）、compiler 与 surefire 插件；生产 jar 仍为零运行时依赖。
- 新增队列存储集成测试与签名测试；surefire 配置包含 `*IT.java`。
- TypeScript 改为 `tsc` 编译产出 `dist/index.js` 与 `dist/index.d.ts`，Node 门槛降至 20，移除实验性 flag。
- 新增 GitHub Actions CI：Java 17 与 Node 20/22 矩阵。
- 新增 `SECURITY.md`。

### 新增能力（P1）

- 队列存储新增 `claimBatch`（批量领取）、`renewLease`（心跳续租）、`list`（条件查询）、`cancel`（取消）、`retryDead`（死信重放）。
- `TaskQueuePolicy` 新增 `CANCELLED` 状态与取消判定。
- 新增 `dev.bedrockkit.queue.worker` 包：`TaskWorker` 运行框架，含领取、心跳续租、执行、确认、取消与死信重放；零运行时依赖。
- 新增 `QueueObserver` 可观测性钩子接口与 NOOP 默认实现，`JdbcTaskQueueStore` 支持注入。
- `SensitiveMasker` 支持自定义规则集（`Masker` 实例）与内置规则开关，静态 API 保持兼容。
- TypeScript `deviceFingerprint` 支持可插拔 hash，新增 `cryptoSubtleFingerprint`（Web Crypto SHA-256）。
- 新增 PostgreSQL 建表脚本 `task_queue_postgresql.sql`。

### 适配示例（P2）

- `docs/adapters/` 提供 Redis、Kafka、Elasticsearch 适配示例说明，不进入核心包。

### 变更破坏性说明

- `TaskQueueStore.succeed` / `fail` 返回值由 `void` 改为 `boolean`。源码层面忽略返回值仍可编译，二进制需重新编译。
