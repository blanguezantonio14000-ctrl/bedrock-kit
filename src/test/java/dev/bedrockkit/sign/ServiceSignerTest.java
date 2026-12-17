package dev.bedrockkit.sign;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 签名加固测试：query/body 篡改、时间窗、nonce 重放。 */
class ServiceSignerTest {

    private static final String SECRET = "test-secret";

    @Test
    void signCoversQueryAndBody() {
        String ts = "1700000000";
        String nonce = "abc123";
        String sig = ServiceSigner.signRequest(SECRET, "POST", "/api/items", "a=1&b=2", "{\"amount\":10}", ts, nonce);

        assertNotEquals(sig, ServiceSigner.signRequest(SECRET, "POST", "/api/items", "a=2&b=1", "{\"amount\":10}", ts, nonce),
                "query 改变必须导致签名变化");
        assertNotEquals(sig, ServiceSigner.signRequest(SECRET, "POST", "/api/items", "a=1&b=2", "{\"amount\":99}", ts, nonce),
                "body 改变必须导致签名变化");
    }

    @Test
    void verifyRejectsTamperedQueryOrBody() {
        String ts = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = "nonce-query";
        String sig = ServiceSigner.signRequest(SECRET, "GET", "/api/items", "a=1", "", ts, nonce);
        ServiceSigner.NonceStore store = ServiceSigner.NonceStores.inMemory();

        assertFalse(ServiceSigner.verifyRequest(SECRET, "GET", "/api/items", "a=2", "", ts, nonce, sig, 300, store));
        assertFalse(ServiceSigner.verifyRequest(SECRET, "GET", "/api/items", "a=1", "tampered", ts, nonce, sig, 300, store));
        assertTrue(ServiceSigner.verifyRequest(SECRET, "GET", "/api/items", "a=1", "", ts, nonce, sig, 300, store));
    }

    @Test
    void verifyRejectsExpiredTimestamp() {
        String ts = String.valueOf(System.currentTimeMillis() / 1000 - 3600);
        String nonce = "nonce-old";
        String sig = ServiceSigner.signRequest(SECRET, "GET", "/api/items", null, null, ts, nonce);
        ServiceSigner.NonceStore store = ServiceSigner.NonceStores.inMemory();
        assertFalse(ServiceSigner.verifyRequest(SECRET, "GET", "/api/items", null, null, ts, nonce, sig, 300, store),
                "超出时间窗必须拒绝");
    }

    @Test
    void verifyRejectsReplayNonce() {
        String ts = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = "nonce-replay";
        String sig = ServiceSigner.signRequest(SECRET, "POST", "/api/pay", null, "{}", ts, nonce);
        ServiceSigner.NonceStore store = ServiceSigner.NonceStores.inMemory();

        assertTrue(ServiceSigner.verifyRequest(SECRET, "POST", "/api/pay", null, "{}", ts, nonce, sig, 300, store));
        assertFalse(ServiceSigner.verifyRequest(SECRET, "POST", "/api/pay", null, "{}", ts, nonce, sig, 300, store),
                "同一 nonce 第二次必须判定为重放");
    }

    @Test
    void verifyRejectsMalformedTimestamp() {
        String sig = ServiceSigner.signRequest(SECRET, "GET", "/api/x", null, null, "not-a-number", "n");
        assertFalse(ServiceSigner.verifyRequest(SECRET, "GET", "/api/x", null, null, "not-a-number", "n", sig, 300,
                ServiceSigner.NonceStores.inMemory()));
    }
}
