package gh.paylink.transfer.web;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.common.web.ApiExceptionHandler;
import gh.paylink.transfer.client.AccountClient;
import gh.paylink.transfer.domain.Transfer;
import gh.paylink.transfer.domain.TransferStatus;
import gh.paylink.transfer.domain.TransferType;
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
import org.springframework.security.core.Authentication;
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
    private final AccountClient accounts;

    public TransferController(TransferService transfers, AccountClient accounts) {
        this.transfers = transfers;
        this.accounts = accounts;
    }

    @PostMapping
    @Operation(summary = "Send money from one wallet to another",
            description = "201 with a COMPLETED transfer. A refused transfer is stored as FAILED and returns "
                    + "the refusal's problem (e.g. 422 INSUFFICIENT_FUNDS) with its transferId. "
                    + "503 SERVICE_UNAVAILABLE means the outcome is not known yet: the transfer stays PENDING.")
    public ResponseEntity<?> create(@Valid @RequestBody CreateTransferRequest request) {
        // Checked before anything is stored: a refused request leaves no transfer behind.
        if (!accounts.callerCanRead(request.sourceAccountId())) {
            throw new PayLinkException(ErrorCode.FORBIDDEN, "You can only send money from your own wallet");
        }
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
    @Operation(summary = "Get a transfer",
            description = "The sender or the recipient can read it; an ADMIN can read any. Anyone else gets 404.")
    public TransferResponse get(@PathVariable UUID id, Authentication caller) {
        Transfer transfer = transfers.get(id);
        if (!isAdmin(caller) && !accounts.callerCanRead(transfer.getSourceAccountId())
                && !callerCanReadDestination(transfer)) {
            // 404, not 403: a customer cannot tell someone else's transfer from one that does not exist.
            throw new PayLinkException(ErrorCode.TRANSFER_NOT_FOUND, "Transfer " + id + " does not exist");
        }
        return TransferResponse.from(transfer);
    }

    @GetMapping
    @Operation(summary = "List transfers into or out of an account, newest first")
    public PageResponse<TransferResponse> list(
            Authentication caller,
            @RequestParam UUID accountId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        if (!isAdmin(caller) && !accounts.callerCanRead(accountId)) {
            throw new PayLinkException(ErrorCode.FORBIDDEN, "You can only list transfers of your own accounts");
        }
        return PageResponse.from(transfers.forAccount(accountId, page, size), TransferResponse::from);
    }

    private boolean callerCanReadDestination(Transfer transfer) {
        if (transfer.getType() != TransferType.WALLET) {
            return false;
        }
        return accounts.callerCanRead(UUID.fromString(transfer.getDestination()));
    }

    private static boolean isAdmin(Authentication caller) {
        return caller.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
    }
}
