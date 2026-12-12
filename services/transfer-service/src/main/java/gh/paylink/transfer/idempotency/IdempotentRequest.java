package gh.paylink.transfer.idempotency;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/**
 * A request sent with an {@code Idempotency-Key}: who sent it, the key, and a hash of what it asks
 * for. The hash is SHA-256 of the validated fields as canonical JSON (sorted keys, amounts with two
 * decimals), so {@code 40} and {@code 40.00} are the same request and field order does not matter.
 */
public record IdempotentRequest(String caller, UUID key, String requestHash) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public static IdempotentRequest walletTransfer(String caller, UUID key, UUID source, UUID destination,
                                                   BigDecimal amount, String narration) {
        return transfer(caller, key, "WALLET", source, destination.toString(), amount, narration);
    }

    /** {@code destination} as stored: a wallet id, or a MoMo number in {@code +233} form. */
    public static IdempotentRequest transfer(String caller, UUID key, String type, UUID source, String destination,
                                             BigDecimal amount, String narration) {
        Map<String, Object> fields = new TreeMap<>();
        fields.put("type", type);
        fields.put("source", source.toString());
        fields.put("destination", destination);
        fields.put("amount", amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString());
        fields.put("narration", narration);
        return new IdempotentRequest(caller, key, sha256(JSON.writeValueAsString(fields)));
    }

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every JVM has SHA-256", e);
        }
    }
}
