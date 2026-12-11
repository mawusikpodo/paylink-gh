package gh.paylink.account.web;

import gh.paylink.account.service.PostingResult;
import gh.paylink.account.service.PostingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Service-to-service API for transfer-service. The gateway does not route {@code /internal/**}. */
@RestController
@RequestMapping("/internal/postings")
@Tag(name = "Postings (internal)", description = "Called by transfer-service; not exposed through the gateway")
public class PostingController {

    private static final Logger log = LoggerFactory.getLogger(PostingController.class);

    private final PostingService postings;

    public PostingController(PostingService postings) {
        this.postings = postings;
    }

    @PostMapping
    @Operation(summary = "Debit one account and credit another",
            description = "Idempotent on (transferId, postingType): a replay returns 200 with replayed=true; "
                    + "the same key with different details returns 422 IDEMPOTENCY_KEY_REUSED.")
    public ResponseEntity<PostingResponse> post(@Valid @RequestBody PostingRequest request) {
        PostingResult result = postings.post(request.toCommand());
        log.info("Posting {} for transfer {} {}", result.postingType(), result.transferId(),
                result.replayed() ? "replayed" : "applied");
        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(PostingResponse.from(result));
    }
}
