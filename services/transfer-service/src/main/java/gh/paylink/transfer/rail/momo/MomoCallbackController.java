package gh.paylink.transfer.rail.momo;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.web.ApiExceptionHandler;
import gh.paylink.transfer.service.TransferService;
import gh.paylink.transfer.service.TransferService.CallbackOutcome;
import io.swagger.v3.oas.annotations.Hidden;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * momo-simulator reports each settled payout here. Internal: the gateway never routes
 * {@code /internal/**}. Trust comes from the signature, not a token. Answers: 200 applied or already
 * applied (duplicates change nothing), 401 bad signature, 404 unknown reference, 409 a result that
 * contradicts the transfer, 503 the reversal could not be posted yet (the rail sends it again).
 */
@Hidden
@RestController
public class MomoCallbackController {

    private static final Logger log = LoggerFactory.getLogger(MomoCallbackController.class);

    private final TransferService transfers;
    private final MomoProperties properties;
    private final JsonMapper json;
    private final Clock clock;

    public MomoCallbackController(TransferService transfers, MomoProperties properties, JsonMapper json, Clock clock) {
        this.transfers = transfers;
        this.properties = properties;
        this.json = json;
        this.clock = clock;
    }

    @PostMapping("/internal/rails/momo/callbacks")
    public ResponseEntity<?> callback(@RequestHeader(name = MomoWebhook.HEADER, required = false) String signature,
                                      @RequestBody String body) {
        if (!MomoWebhook.verify(signature, body, properties.webhookSecret(), clock.instant(),
                properties.callbackTolerance())) {
            log.warn("Refused a MoMo callback with a missing, wrong or stale signature");
            return problem(ErrorCode.UNAUTHENTICATED, "Bad or stale X-Momo-Signature");
        }
        MomoCallback callback;
        try {
            callback = json.readValue(body, MomoCallback.class);
        } catch (JacksonException e) {
            return problem(ErrorCode.VALIDATION_FAILED, "Unreadable callback");
        }
        CallbackOutcome outcome = transfers.momoCallback(callback);
        return switch (outcome) {
            case APPLIED, DUPLICATE, IGNORED -> ResponseEntity.ok().build();
            case UNKNOWN -> problem(ErrorCode.TRANSFER_NOT_FOUND, "No MoMo transfer " + callback.reference());
            case CONFLICT -> problem(ErrorCode.RAIL_RESULT_CONFLICT,
                    "The result contradicts transfer " + callback.reference() + "; an admin must look at it");
            case RETRY_LATER -> problem(ErrorCode.SERVICE_UNAVAILABLE, "Could not apply the result yet; send it again");
        };
    }

    private static ResponseEntity<ProblemDetail> problem(ErrorCode code, String detail) {
        return ResponseEntity.status(code.httpStatus()).body(ApiExceptionHandler.problem(code, detail));
    }
}
