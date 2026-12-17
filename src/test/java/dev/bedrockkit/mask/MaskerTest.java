package dev.bedrockkit.mask;

import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** 可配置脱敏测试：默认规则兼容静态 API，自定义规则与开关生效。 */
class MaskerTest {

    @Test
    void defaultRulesMatchStaticApi() {
        String text = "联系 13800138000，邮箱 zhangsan@example.com";
        assertEquals(SensitiveMasker.redact(text), new Masker().redact(text));
        assertTrue(new Masker().containsSensitive(text));
        assertFalse(new Masker().containsSensitive("无敏感信息"));
    }

    @Test
    void customRuleApplied() {
        Masker masker = new Masker().withRule(new MaskRule(
                "ORDER_NO",
                Pattern.compile("ORD-\\d{6}"),
                s -> "ORD-******"));
        assertEquals("单号 ORD-******", masker.redact("单号 ORD-123456"));
        assertEquals("单号 ORD-123456", SensitiveMasker.redact("单号 ORD-123456"));
    }

    @Test
    void ruleSubsetCanDisableBuiltins() {
        Masker phoneOnly = new Masker(java.util.List.of(new MaskRule(
                "PHONE", Pattern.compile("1[3-9]\\d{9}"), s -> "PHONE_REDACTED")));
        String text = "13800138000 zhangsan@example.com";
        assertEquals("PHONE_REDACTED zhangsan@example.com", phoneOnly.redact(text));
    }
}
