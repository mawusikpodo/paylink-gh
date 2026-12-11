package gh.paylink.transfer.web;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.web.ApiExceptionHandler;
import gh.paylink.transfer.domain.Transfer;
import gh.paylink.transfer.domain.TransferStatus;
import gh.paylink.transfer.service.TransferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/transfers")
@Tag(name = "Transfers", description = "Send money and follow its status")
public class TransferController {

    public static final String TRANSFER_ID = "transferId";

    private final TransferService transfers;

    public TransferController(TransferService transfers) {
        this.transfers = transfers;
    }

    @PostMapping
    @Operation(summary = "Send money from one wallet to another",
            description = "201 with a COMPLETED transfer. A refused transfer is stored as FAILED and returns "
                    + "the refusal's problem (e.g. 422 INSUFFICIENT_FUNDS) with its transferId. "
                    + "503 SERVICE_UNAVAILABLE means the outcome is not known yet: the transfer stays PENDING.")
    public ResponseEntity<?> create(@Valid @RequestBody CreateTransferRequest request) {
        Transfer transfer = transfers.walletToWallet(request.sourceAccountId(), request.destinationAccountId(),
                request.amount(), request.narration());
        URI location = URI.create("/transfers/" + transfer.getId());
        if (transfer.getStatus() == TransferStatus.FAILED) {
            ErrorCode code = transfer.getFailureReason();
            ProblemDetail problem = ApiExceptionHandler.problem(code, "Transfer " + transfer.getId() + " failed");
            problem.setProperty(TRANSFER_ID, transfer.getId());
            return ResponseEntity.status(code.httpStatus()).location(location).body(problem);
        }
        return ResponseEntity.created(location).body(TransferResponse.from(transfer));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a transfer")
    public TransferResponse get(@PathVariable UUID id) {
        return TransferResponse.from(transfers.get(id));
    }

    @GetMapping
    @Operation(summary = "List transfers into or out of an account, newest first")
    public PageResponse<TransferResponse> list(
            @RequestParam UUID accountId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return PageResponse.from(transfers.forAccount(accountId, page, size), TransferResponse::from);
    }
}
