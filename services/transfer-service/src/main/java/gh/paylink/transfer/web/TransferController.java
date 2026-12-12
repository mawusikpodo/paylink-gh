package gh.paylink.transfer.web;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.common.web.ApiExceptionHandler;
import gh.paylink.transfer.client.AccountClient;
import gh.paylink.transfer.domain.Transfer;
import gh.paylink.transfer.domain.TransferStatus;
import gh.paylink.transfer.domain.TransferType;
import gh.paylink.transfer.idempotency.IdempotentRequest;
import gh.paylink.transfer.rail.ProtectionsProperties;
import gh.paylink.transfer.service.TransferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/transfers")
@Tag(name = "Transfers", description = "Send money and follow its status")
public class TransferController {

    public static final String TRANSFER_ID = "transferId";
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String IDEMPOTENT_REPLAYED = "Idempotent-Replayed";

    private final TransferService transfers;
    private final AccountClient accounts;
    private final ProtectionsProperties protections;

    public TransferController(TransferService transfers, AccountClient accounts, ProtectionsProperties protections) {
        this.transfers = transfers;
        this.accounts = accounts;
        this.protections = protections;
    }

    @PostMapping
    @Operation(summary = "Send money from a wallet to another wallet, a MoMo number or a bank account",
            description = "WALLET: 201 with a COMPLETED transfer. MOMO: 202 once the wallet is debited; the "
                    + "transfer is SENT (or DEBITED while the rail is unreachable) and becomes COMPLETED, or "
                    + "REVERSED with the money back in the wallet, when MoMo reports the payout. BANK: the same, with GhIPSS checked "
                    + "for the result; a closed or unknown bank account is REVERSED at once. A refused transfer is stored as FAILED and returns "
                    + "the refusal's problem (e.g. 422 INSUFFICIENT_FUNDS) with its transferId. "
                    + "503 SERVICE_UNAVAILABLE means the outcome is not known yet: the transfer stays PENDING. "
                    + "Send an Idempotency-Key to retry safely.")
    public ResponseEntity<?> create(
            @Parameter(description = "Your own UUID for this transfer. Sending the request again with the same key "
                    + "never moves money twice: you get the first transfer as it stands now, marked "
                    + "Idempotent-Replayed: true. The same key with a different request is 422 "
                    + "IDEMPOTENCY_KEY_REUSED; while the first request is still running it is 409 "
                    + "IDEMPOTENCY_KEY_IN_PROGRESS. Keys last 24 hours.",
                    example = "8a4c2b1e-6f0d-4c3a-9b7e-2d5f1a0c9e84")
            @RequestHeader(name = IDEMPOTENCY_KEY, required = false) @Nullable UUID idempotencyKey,
            @Valid @RequestBody CreateTransferRequest request,
            Authentication caller) {
        TransferType type = request.effectiveType();
        String destination = switch (type) {
            case WALLET -> request.destinationAccountId().toString();
            case MOMO -> request.msisdn();
            case BANK -> Transfer.bankDestination(request.destinationBankCode(), request.destinationAccountNumber());
        };
        // With protections off (measurement only, #55) the key is ignored.
        IdempotentRequest key = idempotencyKey == null || !protections.enabled() ? null : IdempotentRequest.transfer(caller.getName(),
                idempotencyKey, type.name(), request.sourceAccountId(), destination,
                request.amount(), request.narration());
        // A retry gets its answer without asking account-service anything.
        if (key != null) {
            Optional<Transfer> earlier = transfers.replay(key);
            if (earlier.isPresent()) {
                return respond(earlier.get(), true);
            }
        }
        // Checked before anything is stored: a refused request leaves no transfer behind.
        if (!accounts.callerCanRead(request.sourceAccountId())) {
            throw new PayLinkException(ErrorCode.FORBIDDEN, "You can only send money from your own wallet");
        }
        TransferService.Result result = switch (type) {
            case WALLET -> transfers.walletToWallet(key, request.sourceAccountId(), request.destinationAccountId(),
                    request.amount(), request.narration());
            case MOMO -> transfers.toMomo(key, request.sourceAccountId(), request.msisdn(), request.amount(),
                    request.narration());
            case BANK -> transfers.toBank(key, request.sourceAccountId(), request.destinationBankCode(),
                    request.destinationAccountNumber(), request.amount(), request.narration());
        };
        return respond(result.transfer(), result.replayed());
    }

    private static ResponseEntity<?> respond(Transfer transfer, boolean replayed) {
        URI location = URI.create("/transfers/" + transfer.getId());
        ResponseEntity.BodyBuilder response;
        Object body;
        if (transfer.getStatus() == TransferStatus.FAILED) {
            ErrorCode code = transfer.getFailureReason();
            ProblemDetail problem = ApiExceptionHandler.problem(code, "Transfer " + transfer.getId() + " failed");
            problem.setProperty(TRANSFER_ID, transfer.getId());
            response = ResponseEntity.status(code.httpStatus());
            body = problem;
        } else {
            // A wallet transfer is finished at once; a rail transfer is accepted and finishes later.
            response = ResponseEntity.status(transfer.getType() == TransferType.WALLET
                    ? HttpStatus.CREATED : HttpStatus.ACCEPTED);
            body = TransferResponse.from(transfer);
        }
        response.location(location);
        if (replayed) {
            response.header(IDEMPOTENT_REPLAYED, "true");
        }
        return response.body(body);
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
