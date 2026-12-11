package gh.paylink.common.correlation;

import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/**
 * The ID that follows one request through every service. It travels in the
 * {@value #HEADER} header and is logged as {@value #MDC_KEY}.
 */
public final class CorrelationId {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    /** Letters, digits and dashes only, so a caller cannot inject text into the logs. */
    private static final Pattern ALLOWED = Pattern.compile("[A-Za-z0-9-]{1,64}");

    private CorrelationId() {
    }

    /** True when a value received from a caller is safe to keep and log. */
    public static boolean isAcceptable(String value) {
        return value != null && ALLOWED.matcher(value).matches();
    }

    /** The caller's ID when it is acceptable, otherwise a new random UUID. */
    public static String acceptOrCreate(String received) {
        return isAcceptable(received) ? received : UUID.randomUUID().toString();
    }

    /** The ID of the request this thread is working on, if any. */
    public static Optional<String> current() {
        return Optional.ofNullable(MDC.get(MDC_KEY));
    }
}
