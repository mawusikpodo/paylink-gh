package gh.paylink.simulator.momo.callback;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WebhookSignatureTest {

    @Test
    void signsTheTimestampAndBodyTogether() {
        // Expected value from: printf '%s' '1765400000.{"reference":"abc"}' | openssl dgst -sha256 -hmac <secret>
        assertThat(WebhookSignature.header("test-webhook-secret-0123456789abcdef", 1765400000L, "{\"reference\":\"abc\"}"))
                .isEqualTo("t=1765400000,v1=0bb0f23583cf5a650b25462aa93b32268c084c592b7097a46d445652098de7b9");
    }

    @Test
    void anyChangeChangesTheSignature() {
        String secret = "test-webhook-secret-0123456789abcdef";
        String signed = WebhookSignature.header(secret, 1765400000L, "{\"amount\":\"150.00\"}");

        assertThat(WebhookSignature.header(secret, 1765400000L, "{\"amount\":\"151.00\"}")).isNotEqualTo(signed);
        assertThat(WebhookSignature.header(secret, 1765400001L, "{\"amount\":\"150.00\"}")).isNotEqualTo(signed);
        assertThat(WebhookSignature.header(secret + "x", 1765400000L, "{\"amount\":\"150.00\"}")).isNotEqualTo(signed);
    }
}
