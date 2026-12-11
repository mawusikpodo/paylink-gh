package gh.paylink.simulator.momo.web;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.simulator.momo.config.MomoProperties;
import gh.paylink.simulator.momo.faults.FaultInjector;
import gh.paylink.simulator.momo.payment.Kind;
import gh.paylink.simulator.momo.payment.PaymentService;
import gh.paylink.simulator.momo.payment.PaymentService.Accepted;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.security.Principal;
import java.time.Duration;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The operator's API. Every call may meet a fault first: added latency, a 503 before anything is
 * recorded, or a "timeout": the request is recorded, then held for longer than a client would wait.
 */
@RestController
@Tag(name = "Payments", description = "Collections and disbursements; each settles later and is reported by webhook")
public class PaymentController {

    private final PaymentService payments;
    private final FaultInjector faults;
    private final MomoProperties properties;

    public PaymentController(PaymentService payments, FaultInjector faults, MomoProperties properties) {
        this.payments = payments;
        this.faults = faults;
        this.properties = properties;
    }

    @PostMapping("/disbursements")
    @Operation(summary = "Pay money out to a MoMo wallet")
    @ApiResponse(responseCode = "202", description = "Accepted; the result follows by webhook")
    @ApiResponse(responseCode = "200", description = "The reference was used before with the same details: that transaction")
    @ApiResponse(responseCode = "422", description = "The reference was used before with different details",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(hidden = true)))
    @ApiResponse(responseCode = "503", description = "Simulated outage; nothing was recorded",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(hidden = true)))
    public ResponseEntity<TransactionResponse> disburse(@Valid @RequestBody PaymentRequest request, Principal caller) {
        return accept(Kind.DISBURSEMENT, request, caller, "/disbursements/");
    }

    @PostMapping("/collections")
    @Operation(summary = "Collect money from a MoMo wallet (the payer approves on their phone)")
    @ApiResponse(responseCode = "202", description = "Accepted; the result follows by webhook")
    @ApiResponse(responseCode = "200", description = "The reference was used before with the same details: that transaction")
    public ResponseEntity<TransactionResponse> collect(@Valid @RequestBody PaymentRequest request, Principal caller) {
        return accept(Kind.COLLECTION, request, caller, "/collections/");
    }

    @GetMapping("/disbursements/{reference}")
    @Operation(summary = "A disbursement's status, by the client's reference")
    public TransactionResponse disbursement(@PathVariable String reference, Principal caller) {
        return TransactionResponse.of(payments.get(caller.getName(), Kind.DISBURSEMENT, reference));
    }

    @GetMapping("/collections/{reference}")
    @Operation(summary = "A collection's status, by the client's reference")
    public TransactionResponse collection(@PathVariable String reference, Principal caller) {
        return TransactionResponse.of(payments.get(caller.getName(), Kind.COLLECTION, reference));
    }

    private ResponseEntity<TransactionResponse> accept(Kind kind, PaymentRequest request, Principal caller, String path) {
        pause(faults.nextLatency());
        FaultInjector.Outcome outcome = faults.nextCall();
        if (outcome == FaultInjector.Outcome.FAIL) {
            throw new PayLinkException(ErrorCode.SERVICE_UNAVAILABLE, "Simulated outage: nothing was recorded; try again");
        }
        Accepted accepted = payments.accept(caller.getName(), kind, request.reference(), request.msisdn(),
                request.amount(), request.currency(), request.note());
        if (outcome == FaultInjector.Outcome.TIME_OUT) {
            pause(properties.timeoutDelay());
        }
        return ResponseEntity.status(accepted.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .location(URI.create(path + request.reference()))
                .body(TransactionResponse.of(accepted.transaction()));
    }

    private static void pause(Duration delay) {
        if (delay.isZero()) {
            return;
        }
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
