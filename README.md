# 基石 · BedrockKit

零运行时依赖的通用基础设施组件集：脱敏、服务签名、文本相似度、防作弊规则、DB 任务队列与租约回收。

> 全部组件从生产项目中剥离，去掉业务耦合后按通用接口重写。两种语言、一个仓库：Java 17+ 与 TypeScript。
> 与「垣衡」（多租户 + 审计双服务）配套使用，但彼此完全独立。

## 组件清单

| 组件 | 语言 | 依赖 | 用途 |
| --- | --- | --- | --- |
| SensitiveMasker | Java | 零 | 手机号、邮箱、身份证、银行卡脱敏；姓名单独掩码 |
| ServiceSigner | Java | 零 | HMAC-SHA256 + 时间戳 + nonce 服务间签名，含常量时间比较 |
| AnswerSimilarity | Java | 零 | 中文 bigram / 英文 token 双通道 Jaccard 相似度 |
| exam-proctor-core | TypeScript | 零 | 异常缩放、设备指纹、事件去重、严重度聚合、自动处置建议 |
| DB 任务队列 | Java | 零（仅 JDK JDBC） | 幂等入队、租约 CAS 抢占、过期回收、指数退避、死信 |

## 目录结构

```
bedrock-kit/
├── src/main/java/dev/bedrockkit/   # Java 组件
├── src/main/resources/db/          # 任务队列 DDL
├── src/test/java/dev/bedrockkit/   # 零依赖自检（main 方法）
├── ts/                             # TypeScript 组件与测试
├── docs/                           # API 速查与设计说明
└── scripts/                        # 测试脚本
```

## 快速开始

Java 自检（不需要 Maven，不需要下载依赖）：

```bash
bash scripts/run-tests.sh     # Windows 用 scripts\run-tests.bat
```

输出：`BedrockKit Java self-test: N checks passed`

TypeScript 自检（Node 22.6+）：

```bash
cd ts
npm test
```

作为 Maven 依赖：

```xml
<dependency>
  <groupId>dev.bedrockkit</groupId>
  <artifactId>bedrock-kit</artifactId>
  <version>0.1.0</version>
</dependency>
```

任务队列建表：`src/main/resources/db/task_queue_mysql.sql`

## 验证

- Java：固定 HMAC 向量、脱敏边界、中英文相似度、退避与租约策略，全部通过
- TypeScript：6 个 node:test 用例，覆盖缩放、指纹、去重、严重度、自动处置阈值

## 安全须知

- 脱敏是「减少直接标识」，不是匿名化保证，脱敏后文本仍可能包含可推断个人的组合信息。
- 签名密钥必须由环境变量或密钥管理注入，禁止写入源码、配置或日志；校验方必须检查时间窗与 nonce。
- 任务队列的 worker id 必须全局唯一，否则租约失效。
- 防作弊纯函数只能检测与留证，不能物理锁定其他程序；物理锁定需要 Kiosk 客户端。
- 漏洞请通过 GitHub Security Advisories 私下报告。

## 已知限制

- 任务队列 SQL 以 MySQL 8 为主，其他数据库需替换 DDL 与 `CURRENT_TIMESTAMP` 写法。
- `deviceFingerprint()` 是确定性降级算法，不是密码学摘要；高安全场景改用 `crypto.subtle`。
- 死信归档表只提供 DDL，归档搬运由调用方实现。

详见 `docs/API.md` 与 `docs/DESIGN.md`。英文版见 `README.en.md`。

## 许可证

MIT，见 `LICENSE`。
