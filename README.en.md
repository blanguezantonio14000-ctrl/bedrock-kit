# BedrockKit

A collection of zero-runtime-dependency infrastructure components: text masking, service signing,
text similarity, proctor rules, and a DB task queue with leases.

All components were extracted from production code and rewritten with generic interfaces.
One repository, two languages: Java 17+ and TypeScript. Independent from (but compatible with) YuanHeng.

## Components

| Component | Language | Dependencies | Purpose |
| --- | --- | --- | --- |
| SensitiveMasker | Java | none | Mask phone, email, ID card, bank card; separate name masking |
| ServiceSigner | Java | none | HMAC-SHA256 + timestamp + nonce signing with constant-time compare |
| AnswerSimilarity | Java | none | Dual-channel Jaccard similarity (CJK bigram / token) |
| exam-proctor-core | TypeScript | none | Zoom detection, device fingerprint, event dedupe, severity aggregation |
| DB task queue | Java | JDK JDBC only | Idempotent enqueue, lease CAS, expiry recovery, exponential backoff, dead letter |

## Quick start

```bash
bash scripts/run-tests.sh     # Windows: scripts\run-tests.bat
cd ts && npm test
```

Database schema: `src/main/resources/db/task_queue_mysql.sql`

## Security

- Masking reduces direct identifiers; it is not anonymization.
- Inject signing secrets via environment variables or a secret manager. Never commit them.
- Worker IDs must be globally unique for leases to work.
- Proctor functions detect and record; they cannot lock other applications. A Kiosk client is required for that.

## License

MIT. See `LICENSE`. Full docs: `docs/API.md`, `docs/DESIGN.md`, `README.md` (Chinese).
