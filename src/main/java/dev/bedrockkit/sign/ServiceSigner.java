package dev.bedrockkit.sign;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务间请求签名：HMAC-SHA256 + 时间戳 + nonce，防重放与篡改。
 *
 * <p>请求头约定：X-Sig-Ts（unix 秒）、X-Sig-Nonce（单次随机串）、X-Sig（hex 签名）。</p>
 *
 * <p>推荐用 {@link #signRequest} 与 {@link #verifyRequest}：query 与 body 都进入签名，
 * 且校验内置时间窗与 nonce 去重。旧方法保留兼容性，但不覆盖 query/body、也不防重放。</p>
 */
public final class ServiceSigner {
    public static final String SIG_TS_HEADER = "X-Sig-Ts";
    public static final String SIG_NONCE_HEADER = "X-Sig-Nonce";
    public static final String SIG_HEADER = "X-Sig";

    /** 默认签名时间窗（秒），超出即拒绝。 */
    public static final int DEFAULT_MAX_AGE_SECONDS = 300;

    private ServiceSigner() {
    }

    /**
     * 完整请求签名。规范化消息 =
     * METHOD(大写)\nPATH(不含 query)\nQUERY\nSHA256(body)\nTS\nNONCE。
     * query 传原始查询串（不含前导 ?），无则传 null 或空串；body 为原始请求体字符串。
     *
     * @return 小写 hex 签名
     */
    public static String signRequest(String secret, String method, String path, String query,
                                     String body, String ts, String nonce) {
        String message = method.toUpperCase(Locale.ROOT) + "\n" + path + "\n"
                + (query == null ? "" : query) + "\n"
                + sha256Hex(body == null ? "" : body) + "\n"
                + ts + "\n" + nonce;
        return hmacHex(secret, message);
    }

    /**
     * 完整校验：先查时间窗，再查 nonce 是否已使用，最后做常量时间签名比较。
     * 三项全通过才返回 true，返回 true 时 nonce 已被登记，重复调用会被判定为重放。
     *
     * @param maxAgeSeconds 允许的时间窗（秒），建议 {@link #DEFAULT_MAX_AGE_SECONDS}
     * @param nonces        nonce 去重存储，不可为 null
     */
    public static boolean verifyRequest(String secret, String method, String path, String query,
                                        String body, String ts, String nonce, String provided,
                                        int maxAgeSeconds, NonceStore nonces) {
        if (provided == null || nonces == null || ts == null || nonce == null) {
            return false;
        }
        long tsSeconds;
        try {
            tsSeconds = Long.parseLong(ts);
        } catch (NumberFormatException e) {
            return false;
        }
        long now = Instant.now().getEpochSecond();
        if (Math.abs(now - tsSeconds) > Math.max(0, maxAgeSeconds)) {
            return false;
        }
        String expected = signRequest(secret, method, path, query, body, ts, nonce);
        if (!MessageDigestEquals.equals(expected, provided)) {
            return false;
        }
        return nonces.registerIfAbsent(nonce, now + Math.max(0, maxAgeSeconds));
    }

    /** nonce 去重存储：同一 nonce 只能登记成功一次，过期后可被清理复用。 */
    public interface NonceStore {
        /** @return true 表示 nonce 首次出现并已登记；false 表示已使用过（重放）。 */
        boolean registerIfAbsent(String nonce, long expiresAtEpochSecond);
    }

    /** 默认 nonce 存储工厂：单机内存实现，多实例部署须改用 Redis 等共享存储。 */
    public static final class NonceStores {
        private NonceStores() {
        }

        public static NonceStore inMemory() {
            return new InMemoryNonceStore();
        }
    }

    private static final class InMemoryNonceStore implements NonceStore {
        private final ConcurrentHashMap<String, Long> seen = new ConcurrentHashMap<>();

        @Override
        public boolean registerIfAbsent(String nonce, long expiresAtEpochSecond) {
            long now = Instant.now().getEpochSecond();
            seen.entrySet().removeIf(e -> e.getValue() <= now);
            return seen.putIfAbsent(nonce, expiresAtEpochSecond) == null;
        }
    }

    /**
     * 简化签名：规范化消息 = METHOD(大写)\nPATH\nTS\nNONCE，不覆盖 query 与 body。
     *
     * @deprecated 不使用 {@link #signRequest} 签名时，query/body 可被篡改而签名仍通过；
     *             新代码请改用 {@link #signRequest} 与 {@link #verifyRequest}。
     */
    @Deprecated
    public static String sign(String secret, String method, String path, String ts, String nonce) {
        String message = method.toUpperCase(Locale.ROOT) + "\n" + path + "\n" + ts + "\n" + nonce;
        return hmacHex(secret, message);
    }

    /**
     * 简化校验：只比较签名，不校验时间窗与 nonce，因此无法防重放。
     *
     * @deprecated 改用 {@link #verifyRequest}；本方法仅保留既有调用方的兼容性。
     */
    @Deprecated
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

    private static String hmacHex(String secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HmacSHA256 不可用", e);
        }
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 常量时间比较，避免时序侧信道。 */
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
