package gh.paylink.transfer.client;

/**
 * transfer-service could not get its token, so the posting was never sent and nothing moved. Unlike
 * a timeout, the outcome is certain.
 */
public class PostingNotSentException extends RuntimeException {

    public PostingNotSentException(String message, Throwable cause) {
        super(message, cause);
    }
}
