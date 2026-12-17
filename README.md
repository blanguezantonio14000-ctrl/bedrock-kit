# 基石 · BedrockKit

零运行时依赖的通用基础设施组件集：脱敏、服务签名、文本相似度、防作弊规则、DB 任务队列与租约回收。

> 全部组件从生产项目中剥离，去掉业务耦合后按通用接口重写。两种语言、一个仓库：Java 17+ 与 TypeScript。
> 与「垣衡」（多租户 + 审计双服务）配套使用，但彼此完全独立。

## 组件清单

| 组件 | 语言 | 依赖 | 用途 |
| --- | --- | --- | --- |
| SensitiveMasker / Masker | Java | 零 | 手机号、邮箱、身份证、银行卡脱敏；`Masker` 支持自定义规则与规则开关 |
| ServiceSigner | Java | 零 | HMAC-SHA256 服务间签名，覆盖 query/body，含时间窗校验、nonce 去重、常量时间比较 |
| AnswerSimilarity | Java | 零 | 中文 bigram / 英文 token 双通道 Jaccard 相似度 |
| exam-proctor-core | TypeScript | 零 | 异常缩放、设备指纹、事件去重、严重度聚合；指纹支持可插拔 hash 与 `crypto.subtle` |
| DB 任务队列 | Java | 零（仅 JDK JDBC） | 幂等入队、租约 CAS 抢占、批量领取、心跳续租、条件查询、取消、过期回收、指数退避、死信与重放 |
| TaskWorker | Java | 零（仅 JDK） | worker 运行框架：领取→心跳→执行→确认，含取消与死信重放 |
| QueueObserver | Java | 零 | 可观测性钩子接口，默认 NOOP，可桥接任意指标框架 |

## 目录结构

```
bedrock-kit/
├── src/main/java/dev/bedrockkit/   # Java 组件
├── src/main/resources/db/          # 任务队列 DDL
├── src/test/java/dev/bedrockkit/   # JUnit 测试 + 零依赖自检（main 方法）
├── ts/                             # TypeScript 组件（编译产出 dist/）
├── .github/workflows/ci.yml        # Java / TypeScript 双语言 CI
├── docs/                           # API 速查与设计说明
└── scripts/                        # 测试脚本
```

## 快速开始

Java 自检（不需要 Maven，不需要下载依赖）：

```bash
bash scripts/run-tests.sh     # Windows 用 scripts\run-tests.bat
```

输出：`BedrockKit Java self-test: N checks passed`

Java 完整测试（JUnit + H2 数据库集成测试；有 Docker 时自动加跑 Testcontainers 真实 MySQL 8）：

```bash
mvn test
```

TypeScript（Node 20+，先编译再测试）：

```bash
cd ts
npm install
npm test       # tsc 编译 + node:test
npm run build  # 产出 dist/index.js 与 dist/index.d.ts
```

作为 Maven 依赖：

```xml
<dependency>
  <groupId>dev.bedrockkit</groupId>
  <artifactId>bedrock-kit</artifactId>
  <version>0.1.0</version>
</dependency>
```

任务队列建表：MySQL 用 `src/main/resources/db/task_queue_mysql.sql`，PostgreSQL 用 `task_queue_postgresql.sql`。
Redis / Kafka / Elasticsearch 适配示例见 `docs/adapters/README.md`（不进核心、零运行时依赖）。

## 验证

- Java 自检：固定 HMAC 向量、脱敏边界、中英文相似度、退避与租约策略，全部通过
- Java JUnit：24 项（队列 SQL、扩展方法、worker、脱敏规则、签名防重放、Testcontainers 真实 MySQL 可选），本环境 23 通过 1 跳过
- TypeScript：8 个 node:test 用例，覆盖缩放、指纹、去重、严重度、可插拔 hash 与 crypto.subtle

## 安全须知

- 脱敏是「减少直接标识」，不是匿名化保证，脱敏后文本仍可能包含可推断个人的组合信息。
- 签名密钥必须由环境变量或密钥管理注入，禁止写入源码、配置或日志；用 `verifyRequest` 校验时间窗与 nonce，多实例部署须注入共享 `NonceStore`。
- `succeed`/`fail` 返回 false 表示租约失效、写入未生效，调用方必须据此停止后续副作用。
- 任务队列的 worker id 必须全局唯一，否则租约失效；租约与重试时间统一取数据库时钟。
- 防作弊纯函数只能检测与留证，不能物理锁定其他程序；物理锁定需要 Kiosk 客户端。
- 漏洞请通过 GitHub Security Advisories 私下报告。

## 已知限制

- 已提供 MySQL 8 与 PostgreSQL 12+ 建表脚本；其他数据库需自行适配 DDL 与时钟函数。
- `deviceFingerprint()` 是确定性降级算法，不是密码学摘要；高安全场景改用 `cryptoSubtleFingerprint()`。
- 死信归档表只提供 DDL，归档搬运由调用方实现。
- `docs/adapters/` 只有适配示例，核心不提供 Redis / Kafka / ES 实现。

详见 `docs/API.md`、`docs/DESIGN.md`、`SECURITY.md`、`CHANGELOG.md`。英文版见 `README.en.md`。

## 许可证

MIT，见 `LICENSE`。
