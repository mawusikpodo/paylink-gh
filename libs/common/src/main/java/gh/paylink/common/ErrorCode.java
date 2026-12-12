package gh.paylink.common;

/**
 * Error codes shared by every PayLink service. Each one is returned as the {@code code}
 * property of an RFC 7807 problem response, so clients can react to a stable value
 * instead of parsing messages.
 */
public enum ErrorCode {

    VALIDATION_FAILED(400, "The request is invalid"),
    UNAUTHENTICATED(401, "Authentication is required"),
    FORBIDDEN(403, "You are not allowed to perform this action"),
    RESOURCE_NOT_FOUND(404, "The resource does not exist"),
    REQUEST_NOT_SUPPORTED(405, "The request method or media type is not supported"),
    ACCOUNT_NOT_FOUND(404, "The account does not exist"),
    TRANSFER_NOT_FOUND(404, "The transfer does not exist"),
    SIGNUP_NOT_FOUND(404, "The sign-up does not exist"),
    ACCOUNT_NOT_ACTIVE(409, "The account is not active"),
    CUSTOMER_ALREADY_EXISTS(409, "A customer with this phone number already exists"),
    USER_ALREADY_EXISTS(409, "A user with this username already exists"),
    SIGNUP_ALREADY_COMPLETED(409, "This sign-up has already been verified"),
    ONBOARDING_STEP_NOT_ALLOWED(409, "The sign-up is not at a step that allows this"),
    IDENTITY_ALREADY_REGISTERED(409, "This Ghana Card is already registered to another customer"),
    IDEMPOTENCY_KEY_IN_PROGRESS(409, "A request with this idempotency key is still being processed"),
    RAIL_RESULT_CONFLICT(409, "The rail reported a result that contradicts the transfer"),
    OTP_EXPIRED(410, "The code has expired; sign up again for a new one"),
    IDEMPOTENCY_KEY_REUSED(422, "The idempotency key was already used with a different request"),
    INSUFFICIENT_FUNDS(422, "The source account has insufficient funds"),
    OTP_INVALID(422, "The code is not correct"),
    OTP_LOCKED(423, "Too many wrong codes; sign up again for a new one"),
    RATE_LIMITED(429, "Too many requests"),
    RAIL_UNAVAILABLE(503, "The payment rail is temporarily unavailable"),
    SERVICE_UNAVAILABLE(503, "A PayLink service is temporarily unavailable"),
    INTERNAL_ERROR(500, "An unexpected error occurred");

    private final int httpStatus;
    private final String title;

    ErrorCode(int httpStatus, String title) {
        this.httpStatus = httpStatus;
        this.title = title;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String title() {
        return title;
    }

    /** True when the client may retry the same request later without changing it. */
    public boolean isRetryable() {
        return httpStatus == 429 || httpStatus == 503;
    }
}
