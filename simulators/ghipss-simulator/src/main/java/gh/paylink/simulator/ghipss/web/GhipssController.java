package gh.paylink.simulator.ghipss.web;

import gh.paylink.simulator.faults.FaultInjector;
import gh.paylink.simulator.ghipss.config.GhipssProperties;
import gh.paylink.simulator.ghipss.transfer.TransferService;
import gh.paylink.simulator.ghipss.transfer.TransferService.Accepted;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.security.Principal;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The rail's API. Every call may meet a fault first: added latency, a 503 before anything is recorded,
 * or a "timeout": the request is handled, then the answer is held for longer than a client would wait.
 */
@RestController
@Tag(name = "Interbank", description = "Name enquiry and transfers to accounts at other banks")
public class GhipssController {

    private final TransferService transfers;
    private final FaultInjector faults;
    private final GhipssProperties properties;

    public GhipssController(TransferService transfers, FaultInjector faults, GhipssProperties properties) {
        this.transfers = transfers;
        this.faults = faults;
        this.properties = properties;
    }

    @GetMapping("/accounts/{bankCode}/{accountNumber}")
    @Operation(summary = "Name enquiry: who holds an account, and whether it is open")
    @ApiResponse(responseCode = "200", description = "The account; status ACTIVE or CLOSED")
    @ApiResponse(responseCode = "404", description = "No such account at that bank",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(hidden = true)))
    public AccountResponse nameEnquiry(
            @PathVariable @Pattern(regexp = "[0-9]{6}", message = "must be a 6-digit bank code") String bankCode,
            @PathVariable @Pattern(regexp = "[0-9]{10,16}", message = "must be 10 to 16 digits") String accountNumber) {
        FaultInjector.Outcome outcome = faults.beforeCall();
        AccountResponse account = AccountResponse.of(transfers.nameEnquiry(bankCode, accountNumber));
        faults.afterRecording(outcome, properties.timeoutDelay());
        return account;
    }

    @PostMapping("/transfers")
    @Operation(summary = "Send money to a bank account")
    @ApiResponse(responseCode = "202", description = "Accepted; ask for its status until it is SETTLED or REJECTED")
    @ApiResponse(responseCode = "200", description = "The reference was used before with the same details: that transfer")
    @ApiResponse(responseCode = "404", description = "No such account: refused, nothing recorded",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(hidden = true)))
    @ApiResponse(responseCode = "409", description = "The account is closed: refused, nothing recorded",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(hidden = true)))
    @ApiResponse(responseCode = "422", description = "The reference was used before with different details",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(hidden = true)))
    @ApiResponse(responseCode = "503", description = "Simulated outage; nothing was recorded",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(hidden = true)))
    public ResponseEntity<TransferResponse> send(@Valid @RequestBody TransferRequest request, Principal caller) {
        FaultInjector.Outcome outcome = faults.beforeCall();
        Accepted accepted = transfers.accept(caller.getName(), request.reference(), request.bankCode(),
                request.accountNumber(), request.amount(), request.currency(), request.narration());
        faults.afterRecording(outcome, properties.timeoutDelay());
        return ResponseEntity.status(accepted.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .location(URI.create("/transfers/" + request.reference()))
                .body(TransferResponse.of(accepted.transfer()));
    }

    @GetMapping("/transfers/{reference}")
    @Operation(summary = "A transfer's status, by the client's reference")
    public TransferResponse transfer(@PathVariable String reference, Principal caller) {
        return TransferResponse.of(transfers.get(caller.getName(), reference));
    }
}
