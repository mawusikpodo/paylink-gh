package gh.paylink.transfer.client;

import gh.paylink.common.ErrorCode;

/** account-service refused the posting for a business reason; nothing was debited. */
public class PostingRejectedException extends RuntimeException {

    private final ErrorCode code;

    public PostingRejectedException(ErrorCode code, String detail) {
        super(detail);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }
}
