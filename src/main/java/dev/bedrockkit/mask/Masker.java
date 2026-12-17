package dev.bedrockkit.mask;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 可配置脱敏器：按规则顺序对文本脱敏，规则可增删、可自定义掩码函数。
 *
 * <p>零运行时依赖。静态 {@link SensitiveMasker} 保留为默认规则的便捷入口。</p>
 */
public final class Masker {

    private final List<MaskRule> rules;

    public Masker() {
        this(defaultRules());
    }

    public Masker(List<MaskRule> rules) {
        this.rules = new ArrayList<>(rules);
    }

    /** 依次应用全部规则。null / 空串原样返回。 */
    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = text;
        for (MaskRule rule : rules) {
            out = rule.pattern().matcher(out).replaceAll(m -> rule.apply(m.group()));
        }
        return out;
    }

    /** 是否包含任意规则可识别的敏感标识。 */
    public boolean containsSensitive(String text) {
        if (text == null) {
            return false;
        }
        for (MaskRule rule : rules) {
            if (rule.pattern().matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    public Masker withRule(MaskRule rule) {
        List<MaskRule> next = new ArrayList<>(rules);
        next.add(rule);
        return new Masker(next);
    }

    /** 内置规则：身份证、手机号、银行卡、邮箱。顺序与静态实现一致。 */
    public static List<MaskRule> defaultRules() {
        List<MaskRule> out = new ArrayList<>();
        out.add(new MaskRule("ID_CARD", Pattern.compile("(?<!\\d)(\\d{17}[0-9Xx])(?!\\d)"),
                s -> keep(s, 6, 4)));
        out.add(new MaskRule("PHONE", Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)"),
                s -> keep(s, 3, 4)));
        out.add(new MaskRule("BANK_CARD", Pattern.compile("(?<!\\d)(\\d{16,19})(?!\\d)"),
                s -> keep(s, 4, 4)));
        out.add(new MaskRule("EMAIL", Pattern.compile("(?<!\\w)([A-Za-z0-9._%+-]+)@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})"),
                s -> {
                    int at = s.indexOf('@');
                    return s.charAt(0) + "***@" + s.substring(at + 1);
                }));
        return out;
    }

    private static String keep(String raw, int head, int tail) {
        int n = raw.length();
        if (n <= head + tail) {
            return raw;
        }
        int t = Math.min(tail, Math.max(0, n - head));
        int mid = Math.max(1, n - head - t);
        return raw.substring(0, head) + "*".repeat(mid) + raw.substring(n - t);
    }
}
