package gh.paylink.transfer.web;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.web.ApiExceptionHandler;
import gh.paylink.transfer.service.TransferOutcomeUnknownException;
import java.net.URI;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TransferExceptionHandler {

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
