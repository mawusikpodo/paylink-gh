package gh.paylink.gateway;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.web.ApiExceptionHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;

/** A service that is down or too slow is 503 {@code SERVICE_UNAVAILABLE}, not the shared handler's 500. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class UpstreamErrorAdvice {

    private static final Logger log = LoggerFactory.getLogger(UpstreamErrorAdvice.class);

    @ExceptionHandler(ResourceAccessException.class)
    public ResponseEntity<ProblemDetail> upstreamUnavailable(ResourceAccessException ex) {
        log.warn("Upstream service did not answer: {}", ex.getMessage());
        ErrorCode code = ErrorCode.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(code.httpStatus())
                .body(ApiExceptionHandler.problem(code, "The service is unavailable. Try again shortly."));
    }
}
