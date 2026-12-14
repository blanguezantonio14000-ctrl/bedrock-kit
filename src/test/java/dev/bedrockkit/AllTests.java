package dev.bedrockkit;

import dev.bedrockkit.mask.SensitiveMasker;
import dev.bedrockkit.queue.TaskQueuePolicy;
import dev.bedrockkit.sign.ServiceSigner;
import dev.bedrockkit.similarity.AnswerSimilarity;

import java.time.LocalDateTime;
import java.util.List;

/** 零依赖自检：用 main 方法运行，不需要 JUnit。所有失败抛 AssertionError。 */
public final class AllTests {

    private static int passed = 0;

    public static void main(String[] args) {
        maskPhoneAndEmail();
        maskIdAndBankCard();
        maskKeepsBusinessWords();
        maskNullSafe();
        signFixedVector();
        signVerifyAndCase();
        similarityChinese();
        similarityEnglishAndBoundaries();
        similaritySuspects();
        policyBackoff();
        policyLeaseAndDeadLetter();

        System.out.println("BedrockKit Java self-test: " + passed + " checks passed");
    }

    private static void maskPhoneAndEmail() {
        String out = SensitiveMasker.redact("联系人 13800138000，邮箱 zhangsan@example.com");
        check(!out.contains("13800138000"), "手机号未脱敏");
        check(out.contains("138****8000"), "手机号掩码格式错误");
        check(!out.contains("zhangsan@example.com"), "邮箱未脱敏");
        check(out.contains("z***@example.com"), "邮箱掩码格式错误");
        check(!SensitiveMasker.containsSensitive(out), "脱敏后仍判定含敏感信息");
    }

    private static void maskIdAndBankCard() {
        String id = "110101199001011234";
        String out = SensitiveMasker.redact("身份证:" + id);
        check(!out.contains(id), "身份证未脱敏");
        check(out.contains("110101********1234"), "身份证掩码格式错误");
        String card = "6222021234567890123";
        check(!SensitiveMasker.redact("卡号 " + card).contains(card), "银行卡未脱敏");
    }

    private static void maskKeepsBusinessWords() {
        String text = "熟悉 Java / Spring Boot，本科学历，3 年经验";
        check(text.equals(SensitiveMasker.redact(text)), "业务关键词被误脱敏");
        check("张*".equals(SensitiveMasker.maskName("张三")), "姓名掩码错误");
        check("张".equals(SensitiveMasker.maskName("张")), "单字姓名应原样返回");
    }

    private static void maskNullSafe() {
        check(SensitiveMasker.redact(null) == null, "null 应原样返回");
        check("".equals(SensitiveMasker.redact("")), "空串应原样返回");
        check(!SensitiveMasker.containsSensitive(null), "null 不含敏感信息");
    }

    private static void signFixedVector() {
        String sig = ServiceSigner.sign("test-secret", "get", "/api/v1/test", "1700000000", "abc123");
        check(VECTOR.equals(sig), "HMAC 固定向量不一致: " + sig);
    }

    private static void signVerifyAndCase() {
        String ts = "1700000000";
        String nonce = "abc123";
        String path = "/api/v1/test";
        String sig = ServiceSigner.sign("test-secret", "POST", path, ts, nonce);
        check(ServiceSigner.verify("test-secret", "POST", path, ts, nonce, sig), "正确签名校验失败");
        check(!ServiceSigner.verify("test-secret", "POST", path, ts, nonce, sig.toUpperCase()), "大小写不同的签名应失败");
        check(!ServiceSigner.verify("wrong-secret", "POST", path, ts, nonce, sig), "错误密钥应校验失败");
        check(!ServiceSigner.verify("test-secret", "POST", path, ts, nonce, null), "空签名应校验失败");
        check(ServiceSigner.newNonce().length() == 32, "nonce 长度错误");
    }

    private static void similarityChinese() {
        check(near(1.0, AnswerSimilarity.of("数据库索引的底层原理是B加树", "数据库索引的底层原理是B加树")), "完全相同应为 1.0");
        double diff = AnswerSimilarity.of("缓存穿透用布隆过滤器解决", "分布式锁用redis的setnx实现");
        check(diff < 0.3, "不同主题应低相似，实际=" + diff);
        double near = AnswerSimilarity.of("线程安全依靠锁和原子类保证并发正确", "线程安全依靠锁和原子类保证并发的准确性");
        check(near >= 0.5, "高度雷同应高相似，实际=" + near);
    }

    private static void similarityEnglishAndBoundaries() {
        check(near(1.0, AnswerSimilarity.of("redis cache and database lock", "redis cache and database lock")), "英文完全相同应为 1.0");
        double diff = AnswerSimilarity.of("redis cache database", "kafka queue stream");
        check(diff < 0.2, "不同英文词集应低相似，实际=" + diff);
        check(near(1.0, AnswerSimilarity.of(null, null)), "双空应为 1.0");
        check(near(0.0, AnswerSimilarity.of("", "有内容")), "一空一非空应为 0.0");
    }

    private static void similaritySuspects() {
        List<String> texts = List.of(
                "线程安全依靠锁和原子类保证并发正确",
                "线程安全依靠锁和原子类保证并发正确",
                "缓存穿透用布隆过滤器解决");
        List<AnswerSimilarity.Pair> suspects = AnswerSimilarity.findSuspects(texts, 0.9);
        check(suspects.size() == 1, "仅雷同的一对应命中");
        check(suspects.get(0).i() == 0 && suspects.get(0).j() == 1, "命中下标错误");
    }

    private static void policyBackoff() {
        check(TaskQueuePolicy.backoffSeconds(0, 300) == 0, "attempt=0 应立即可重试");
        check(TaskQueuePolicy.backoffSeconds(1, 300) == 1, "attempt=1 应为 1s");
        check(TaskQueuePolicy.backoffSeconds(2, 300) == 2, "attempt=2 应为 2s");
        check(TaskQueuePolicy.backoffSeconds(3, 300) == 4, "attempt=3 应为 4s");
        check(TaskQueuePolicy.backoffSeconds(20, 300) == 300, "退避应被 cap 截断");
    }

    private static void policyLeaseAndDeadLetter() {
        LocalDateTime now = LocalDateTime.now();
        check(TaskQueuePolicy.isLeaseExpired(now.minusSeconds(1), now), "过期租约应判定为过期");
        check(!TaskQueuePolicy.isLeaseExpired(now.plusSeconds(1), now), "未到期租约不应判定为过期");
        check(!TaskQueuePolicy.isLeaseExpired(null, now), "空租约不算过期");
        check(TaskQueuePolicy.isClaimable("PENDING", now.minusSeconds(1), null, now), "满足条件应可领取");
        check(!TaskQueuePolicy.isClaimable("RUNNING", now.minusSeconds(1), null, now), "RUNNING 不可领取");
        check(!TaskQueuePolicy.isClaimable("PENDING", now.plusSeconds(1), null, now), "未到重试时间不可领取");
        check(TaskQueuePolicy.shouldDeadLetter(5, 5), "达到最大次数应进死信");
        check(!TaskQueuePolicy.shouldDeadLetter(4, 5), "未达最大次数不应进死信");
        check("unknown".equals(TaskQueuePolicy.safeError(null)), "空错误应有默认值");
    }

    private static boolean near(double expected, double actual) {
        return Math.abs(expected - actual) < 0.001;
    }

    private static void check(boolean ok, String message) {
        passed++;
        if (!ok) {
            throw new AssertionError(message);
        }
    }

    private static final String VECTOR = "c4dce9d484c80eecbbe48dd0299e353903178fbac13d12e074281b8864473afa";
}
