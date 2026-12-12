package gh.paylink.transfer.rail;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.transfer.rail.momo.MomoWebhook;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class MomoWebhookTest {

    private static final String SECRET = "test-webhook-secret-0123456789abcdef";
    private static final String BODY = "{\"reference\":\"abc\"}";
    private static final Instant SIGNED_AT = Instant.ofEpochSecond(1765400000L);
    private static final Duration TOLERANCE = Duration.ofMinutes(5);

    @Test
    void matchesTheSimulatorsSignature() {
        // The same vector as momo-simulator's WebhookSignatureTest, from openssl dgst -sha256 -hmac.
        String header = "t=1765400000,v1=0bb0f23583cf5a650b25462aa93b32268c084c592b7097a46d445652098de7b9";

        assertThat(MomoWebhook.sign(SECRET, 1765400000L, BODY)).isEqualTo(header);
        assertThat(MomoWebhook.verify(header, BODY, SECRET, SIGNED_AT.plusSeconds(30), TOLERANCE)).isTrue();
    }

    @Test
    void refusesAnythingElse() {
        String header = MomoWebhook.sign(SECRET, SIGNED_AT.getEpochSecond(), BODY);

        assertThat(MomoWebhook.verify(header, BODY + " ", SECRET, SIGNED_AT, TOLERANCE)).isFalse();
        assertThat(MomoWebhook.verify(header, BODY, SECRET + "x", SIGNED_AT, TOLERANCE)).isFalse();
        assertThat(MomoWebhook.verify(header, BODY, SECRET, SIGNED_AT.plus(Duration.ofMinutes(6)), TOLERANCE)).isFalse();
        assertThat(MomoWebhook.verify(header, BODY, SECRET, SIGNED_AT.minus(Duration.ofMinutes(6)), TOLERANCE)).isFalse();
        assertThat(MomoWebhook.verify(null, BODY, SECRET, SIGNED_AT, TOLERANCE)).isFalse();
        assertThat(MomoWebhook.verify("t=abc,v1=00", BODY, SECRET, SIGNED_AT, TOLERANCE)).isFalse();
        assertThat(MomoWebhook.verify("v1=" + header.substring(header.indexOf("v1=") + 3), BODY, SECRET, SIGNED_AT,
                TOLERANCE)).isFalse();
        assertThat(MomoWebhook.verify("garbage", BODY, SECRET, SIGNED_AT, TOLERANCE)).isFalse();
    }
}
