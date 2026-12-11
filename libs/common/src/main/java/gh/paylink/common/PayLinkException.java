package gh.paylink.common;

import java.util.Objects;

/**
 * A business-rule failure that maps to an {@link ErrorCode}. The shared web handler turns it
 * into an RFC 7807 problem response; the message becomes the problem's {@code detail}, so it
 * must be safe to show to a client.
 */
public class PayLinkException extends RuntimeException {

    private final ErrorCode code;

    public PayLinkException(ErrorCode code, String detail) {
        super(detail);
        this.code = Objects.requireNonNull(code, "code");
    }

    public PayLinkException(ErrorCode code) {
        this(code, code.title());
    }

    public ErrorCode code() {
        return code;
    }
}
