package dev.bedrockkit.sign;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/**
 * 服务间请求签名：HMAC-SHA256 + 时间戳 + nonce，防重放与篡改。
 *
 * <p>规范化消息 = {@code METHOD(大写)\nPATH(不含 query)\nTS\nNONCE}，
 * 签名为其 HMAC-SHA256 的小写 hex。密钥由环境变量或密钥管理注入，不落盘、不写死。</p>
 *
 * <p>请求头约定：</p>
 * <pre>
 *   X-Sig-Ts:    unix 秒
 *   X-Sig-Nonce: 单次随机串
 *   X-Sig:       hex 签名
 * </pre>
 *
 * <p>校验方必须同时检查时间窗与 nonce 未使用过，否则签名本身无法防重放。
 * 本类只负责生成签名，时间窗与 nonce 存储由调用方实现。</p>
 */
public final class ServiceSigner {
    public static final String SIG_TS_HEADER = "X-Sig-Ts";
    public static final String SIG_NONCE_HEADER = "X-Sig-Nonce";
    public static final String SIG_HEADER = "X-Sig";

    private ServiceSigner() {
    }

    /** 计算规范化消息的 HMAC-SHA256 小写 hex。 */
    public static String sign(String secret, String method, String path, String ts, String nonce) {
        String message = method.toUpperCase(Locale.ROOT) + "\n" + path + "\n" + ts + "\n" + nonce;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HmacSHA256 不可用", e);
        }
    }

    /** 常量时间比较，避免时序侧信道。 */
    public static boolean verify(String secret, String method, String path, String ts, String nonce, String provided) {
        if (provided == null) {
            return false;
        }
        String expected = sign(secret, method, path, ts, nonce);
        return MessageDigestEquals.equals(expected, provided);
    }

    public static String nowTs() {
        return String.valueOf(Instant.now().getEpochSecond());
    }

    public static String newNonce() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static final class MessageDigestEquals {
        static boolean equals(String a, String b) {
            if (a.length() != b.length()) {
                return false;
            }
            int diff = 0;
            for (int i = 0; i < a.length(); i++) {
                diff |= a.charAt(i) ^ b.charAt(i);
            }
            return diff == 0;
        }
    }
}
