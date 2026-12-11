package gh.paylink.onboarding.otp;

import gh.paylink.onboarding.config.OnboardingProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Six-digit one-time codes. Only an HMAC-SHA256 of the code (keyed with the server's
 * {@code ONBOARDING_OTP_KEY}, and bound to the sign-up id) is stored: a plain hash of a 6-digit code
 * falls to a million guesses, but without the key the stored value tells an attacker nothing.
 */
@Component
public class OtpCodes {

    private static final HexFormat HEX = HexFormat.of();

    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    public OtpCodes(OnboardingProperties properties) {
        this.key = new SecretKeySpec(HEX.parseHex(properties.otp().key()), "HmacSHA256");
    }

    /** 000000 to 999999, leading zeros kept. */
    public String generate() {
        return String.format("%06d", random.nextInt(1_000_000));
    }

    /** Bound to the sign-up, so one sign-up's stored value is no use against another's. */
    public String hash(UUID signupId, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update(signupId.toString().getBytes(StandardCharsets.UTF_8));
            mac.update((byte) ':');
            return HEX.formatHex(mac.doFinal(code.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    /** Constant time, so response time says nothing about how much of the code was right. */
    public boolean matches(UUID signupId, String code, String storedHash) {
        return MessageDigest.isEqual(
                hash(signupId, code).getBytes(StandardCharsets.US_ASCII),
                storedHash.getBytes(StandardCharsets.US_ASCII));
    }
}
