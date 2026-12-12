package gh.paylink.transfer.web;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.transfer.rail.RailUnavailableException;
import gh.paylink.transfer.rail.ghipss.GhipssClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** #54: name enquiry, so the customer sees whose account it is before sending money to it. */
@RestController
@Tag(name = "Banks", description = "Look up a bank account before sending money to it")
public class BankController {

    private final GhipssClient ghipss;

    public BankController(GhipssClient ghipss) {
        this.ghipss = ghipss;
    }

    @GetMapping("/banks/{bankCode}/accounts/{accountNumber}")
    @Operation(summary = "Name enquiry: who holds a bank account, and whether it can receive money")
    @ApiResponse(responseCode = "200", description = "The account holder's name; status ACTIVE or CLOSED")
    @ApiResponse(responseCode = "404", description = "ACCOUNT_NOT_FOUND: no such account at that bank",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(hidden = true)))
    @ApiResponse(responseCode = "503", description = "RAIL_UNAVAILABLE: GhIPSS did not answer; try again",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(hidden = true)))
    public GhipssClient.BankAccount nameEnquiry(
            @PathVariable @Pattern(regexp = "[0-9]{6}", message = "must be a 6-digit bank code") String bankCode,
            @PathVariable @Pattern(regexp = "[0-9]{10,16}", message = "must be 10 to 16 digits") String accountNumber) {
        try {
            return ghipss.nameEnquiry(bankCode, accountNumber).orElseThrow(() -> new PayLinkException(
                    ErrorCode.ACCOUNT_NOT_FOUND, "No account " + accountNumber + " at bank " + bankCode));
        } catch (RailUnavailableException e) {
            throw new PayLinkException(ErrorCode.RAIL_UNAVAILABLE, "GhIPSS did not answer; try again");
        }
    }
}
