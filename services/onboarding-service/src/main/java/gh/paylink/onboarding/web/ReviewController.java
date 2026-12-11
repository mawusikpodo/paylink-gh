package gh.paylink.onboarding.web;

import gh.paylink.onboarding.domain.SignupStatus;
import gh.paylink.onboarding.service.KycService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequestMapping("/onboarding/signups")
@Tag(name = "KYC review (ADMIN)", description = "Needs an ADMIN's token")
public class ReviewController {

    private final KycService kyc;

    public ReviewController(KycService kyc) {
        this.kyc = kyc;
    }

    @GetMapping
    @Operation(summary = "List sign-ups by status, oldest submission first",
            description = "Defaults to the review queue (KYC_SUBMITTED).")
    public PageResponse<ReviewItem> list(@RequestParam(defaultValue = "KYC_SUBMITTED") SignupStatus status,
                                         @RequestParam(defaultValue = "0") @Min(0) int page,
                                         @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return PageResponse.from(kyc.queue(status, page, size), ReviewItem::from);
    }

    @GetMapping(path = "/{id}/selfie", produces = {MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE})
    @Operation(summary = "The sign-up's selfie", description = "Not cached anywhere (Cache-Control: no-store).")
    public ResponseEntity<byte[]> selfie(@PathVariable UUID id) {
        KycService.Selfie selfie = kyc.selfie(id);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType("png".equals(selfie.extension()) ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG)
                .body(selfie.content());
    }

    @PostMapping("/{id}/approve")
    @Operation(summary = "Approve the KYC and open the customer's wallet",
            description = "Opens the GHS wallet in account-service. If that fails (503), the sign-up is still "
                    + "KYC_SUBMITTED and approving again is safe.")
    public ReviewItem approve(@PathVariable UUID id, Authentication admin) {
        return ReviewItem.from(kyc.approve(id, admin.getName()));
    }

    @PostMapping("/{id}/reject")
    @Operation(summary = "Reject the KYC with a reason the customer sees", description = "The customer can submit again.")
    public ReviewItem reject(@PathVariable UUID id, @Valid @RequestBody RejectRequest request, Authentication admin) {
        return ReviewItem.from(kyc.reject(id, request.reason(), admin.getName()));
    }
}
