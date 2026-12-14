package dev.bedrockkit.mask;

import java.util.regex.Pattern;

/**
 * 通用文本脱敏器：在文本进入向量库、日志或第三方模型请求体之前，抹掉可直接定位自然人的字段。
 *
 * <p>纯静态实现，零外部依赖。只脱敏高敏感标识，不脱敏技能、学历、公司名等分析必需信息；
 * 姓名单独用 {@link #maskName(String)} 处理，不在正文中全局替换，避免误伤常用词。</p>
 *
 * <p>规则：</p>
 * <ul>
 *   <li>手机号 1[3-9]\d{9} → 前 3 + **** + 后 4</li>
 *   <li>邮箱 → 首字符 + *** + @域名</li>
 *   <li>身份证 18 位 → 前 6 + ******** + 后 4</li>
 *   <li>银行卡 16-19 位连续数字 → 前 4 + **** + 后 4</li>
 * </ul>
 */
public final class SensitiveMasker {

    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)");
    private static final Pattern EMAIL = Pattern.compile("(?<!\\w)([A-Za-z0-9._%+-]+)@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})");
    private static final Pattern ID_CARD = Pattern.compile("(?<!\\d)(\\d{17}[0-9Xx])(?!\\d)");
    private static final Pattern BANK_CARD = Pattern.compile("(?<!\\d)(\\d{16,19})(?!\\d)");

    private SensitiveMasker() {
    }

    /** 对整段文本脱敏。null / 空串安全，原样返回。 */
    public static String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = ID_CARD.matcher(text).replaceAll(m -> maskKeep(m.group(1), 6, 4));
        out = PHONE.matcher(out).replaceAll(m -> maskKeep(m.group(1), 3, 4));
        out = BANK_CARD.matcher(out).replaceAll(m -> maskKeep(m.group(1), 4, 4));
        out = EMAIL.matcher(out).replaceAll(m -> maskEmail(m.group(1), m.group(2)));
        return out;
    }

    /** 姓名：保留姓，其余用 * 代替；单字姓名原样返回。 */
    public static String maskName(String name) {
        if (name == null || name.isBlank()) {
            return name;
        }
        String n = name.trim();
        if (n.length() <= 1) {
            return n;
        }
        return n.charAt(0) + "*".repeat(n.length() - 1);
    }

    /** 手机号掩码，保留前 3 后 4。 */
    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return phone;
        }
        return maskKeep(phone.trim(), 3, 4);
    }

    /** 邮箱掩码：首字符 + *** + @域名。 */
    public static String maskEmail(String email) {
        if (email == null || !email.contains("@")) {
            return email;
        }
        int at = email.indexOf('@');
        return maskEmail(email.substring(0, at), email.substring(at + 1));
    }

    private static String maskEmail(String local, String domain) {
        if (local == null || local.isEmpty()) {
            return "***@" + domain;
        }
        return local.charAt(0) + "***@" + domain;
    }

    /** 保留前 keepHead 与后 keepTail，中间全部用 * 替代（长度不变）。 */
    private static String maskKeep(String raw, int keepHead, int keepTail) {
        int n = raw.length();
        if (n <= keepHead + keepTail) {
            return raw;
        }
        int tail = Math.min(keepTail, Math.max(0, n - keepHead));
        int mid = Math.max(1, n - keepHead - tail);
        return raw.substring(0, keepHead) + "*".repeat(mid) + raw.substring(n - tail);
    }

    /** 是否包含任意可识别的敏感标识。 */
    public static boolean containsSensitive(String text) {
        if (text == null) {
            return false;
        }
        return PHONE.matcher(text).find()
                || EMAIL.matcher(text).find()
                || ID_CARD.matcher(text).find()
                || BANK_CARD.matcher(text).find();
    }
}
