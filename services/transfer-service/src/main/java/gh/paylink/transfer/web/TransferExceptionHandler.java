package gh.paylink.transfer.web;

import gh.paylink.common.ErrorCode;
import gh.paylink.transfer.client.AccountServiceUnavailableException;
import gh.paylink.common.web.ApiExceptionHandler;
import gh.paylink.transfer.idempotency.KeyInProgressException;
import gh.paylink.transfer.service.TransferOutcomeUnknownException;
import java.net.URI;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TransferExceptionHandler {

    /** account-service gave no answer to an access check: nothing was stored or sent. */
    @ExceptionHandler(AccountServiceUnavailableException.class)
    public ResponseEntity<ProblemDetail> accountServiceUnavailable(AccountServiceUnavailableException ex) {
        ErrorCode code = ErrorCode.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(code.httpStatus())
                .body(ApiExceptionHandler.problem(code, "account-service is unavailable; nothing was sent"));
    }

    /** #52: the key's first request has not finished; retry shortly, or read the transfer. */
    @ExceptionHandler(KeyInProgressException.class)
    public ResponseEntity<ProblemDetail> keyInProgress(KeyInProgressException ex) {
        ErrorCode code = ErrorCode.IDEMPOTENCY_KEY_IN_PROGRESS;
        ProblemDetail problem = ApiExceptionHandler.problem(code, ex.getMessage());
        ResponseEntity.BodyBuilder response = ResponseEntity.status(code.httpStatus()).header(HttpHeaders.RETRY_AFTER, "1");
        if (ex.transferId() != null) {
            problem.setProperty(TransferController.TRANSFER_ID, ex.transferId());
            response.location(URI.create("/transfers/" + ex.transferId()));
        }
        return response.body(problem);
    }

    /** Tells the client the transfer exists but is not settled, so it can poll instead of resending. */
    @ExceptionHandler(TransferOutcomeUnknownException.class)
    public ResponseEntity<ProblemDetail> outcomeUnknown(TransferOutcomeUnknownException ex) {
        ErrorCode code = ErrorCode.SERVICE_UNAVAILABLE;
        ProblemDetail problem = ApiExceptionHandler.problem(code,
                "Transfer " + ex.transferId() + " is pending. Check its status before sending again.");
        problem.setProperty(TransferController.TRANSFER_ID, ex.transferId());
        return ResponseEntity.status(code.httpStatus())
                .location(URI.create("/transfers/" + ex.transferId()))
                .body(problem);
    }
}
