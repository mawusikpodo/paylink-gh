package gh.paylink.account.web;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.web.ApiExceptionHandler;
import java.util.Locale;
import java.util.Map;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The service checks every rule before writing, but database constraints are the last line of
 * defence against races. This maps the constraints a client can trip onto stable error codes.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DataIntegrityExceptionHandler {

    private static final Map<String, ErrorCode> CONSTRAINTS = Map.of(
            "customer_phone_number_uk", ErrorCode.CUSTOMER_ALREADY_EXISTS,
            "ledger_entry_posting_uk", ErrorCode.IDEMPOTENCY_KEY_REUSED,
            "account_wallet_balance_ck", ErrorCode.INSUFFICIENT_FUNDS);

    private final ApiExceptionHandler fallback = new ApiExceptionHandler();

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> handle(DataIntegrityViolationException ex) {
        ErrorCode code = ex.getCause() instanceof ConstraintViolationException violation
                && violation.getConstraintName() != null
                ? CONSTRAINTS.get(violation.getConstraintName().toLowerCase(Locale.ROOT))
                : null;
        if (code == null) {
            return fallback.handleUnexpected(ex);
        }
        return ResponseEntity.status(code.httpStatus()).body(ApiExceptionHandler.problem(code, code.title()));
    }
}
