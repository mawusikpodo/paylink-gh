package gh.paylink.onboarding.service;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.common.audit.AuditTrail;
import gh.paylink.onboarding.client.AccountClient;
import gh.paylink.onboarding.documents.DocumentStore;
import gh.paylink.onboarding.domain.Signup;
import gh.paylink.onboarding.domain.SignupRepository;
import gh.paylink.onboarding.domain.SignupStatus;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * #28: the customer's KYC details, and an ADMIN's approval that opens the wallet. Logs name the
 * sign-up only: never the name, phone, card number or date of birth.
 */
@Service
public class KycService {

    public static final int MAX_SELFIE_BYTES = 2 * 1024 * 1024;
    public static final int MIN_AGE = 18;
    private static final LocalDate EARLIEST_BIRTH = LocalDate.of(1900, 1, 1);
    private static final ZoneId GHANA = ZoneId.of("Africa/Accra");

    private static final Logger log = LoggerFactory.getLogger(KycService.class);

    private final SignupRepository signups;
    private final DocumentStore documents;
    private final AccountClient accounts;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final AuditTrail audit;

    public KycService(SignupRepository signups, DocumentStore documents, AccountClient accounts, Clock clock,
                      TransactionTemplate tx, AuditTrail audit) {
        this.signups = signups;
        this.documents = documents;
        this.accounts = accounts;
        this.clock = clock;
        this.tx = tx;
        this.audit = audit;
    }

    /** A selfie: its bytes and the image type its first bytes show. */
    public record Selfie(byte[] content, String extension) {
    }

    public Signup submit(UUID customer, String ghanaCardNumber, LocalDate dateOfBirth, byte[] selfie) {
        String extension = checkDetails(dateOfBirth, selfie);
        Signup current = signups.findByAuthUserId(customer)
                .orElseThrow(() -> new PayLinkException(ErrorCode.SIGNUP_NOT_FOUND, "No sign-up for this login."));
        requireStep(current, "submit KYC", SignupStatus.PHONE_VERIFIED, SignupStatus.REJECTED);
        // Stored before the row changes: a failure below leaves an unused file, never a row without its file.
        String key = documents.put(current.getId(), "selfie", extension, selfie);
        try {
            return tx.execute(status -> {
                Signup signup = signups.findByAuthUserIdForUpdate(customer).orElseThrow();
                requireStep(signup, "submit KYC", SignupStatus.PHONE_VERIFIED, SignupStatus.REJECTED);
                if (signups.cardHeldByAnother(ghanaCardNumber, signup.getId())) {
                    throw new PayLinkException(ErrorCode.IDENTITY_ALREADY_REGISTERED);
                }
                signup.submitKyc(ghanaCardNumber, dateOfBirth, key, clock.instant());
                signups.saveAndFlush(signup);
                log.info("Sign-up {} submitted KYC", signup.getId());
                return signup;
            });
        } catch (DataIntegrityViolationException e) {
            // Two sign-ups racing for one card. Postgres puts the card number in its message: never log it.
            throw new PayLinkException(ErrorCode.IDENTITY_ALREADY_REGISTERED);
        }
    }

    public Signup mine(UUID customer) {
        return signups.findByAuthUserId(customer)
                .orElseThrow(() -> new PayLinkException(ErrorCode.SIGNUP_NOT_FOUND, "No sign-up for this login."));
    }

    public Page<Signup> queue(SignupStatus status, int page, int size) {
        return signups.findByStatusOrderByKycSubmittedAtAscCreatedAtAsc(status, PageRequest.of(page, size));
    }

    public Selfie selfie(UUID signupId) {
        Signup signup = signups.findById(signupId).orElseThrow(() -> new PayLinkException(ErrorCode.SIGNUP_NOT_FOUND));
        if (signup.getSelfieKey() == null) {
            throw new PayLinkException(ErrorCode.RESOURCE_NOT_FOUND, "This sign-up has no selfie yet.");
        }
        byte[] content = documents.get(signup.getSelfieKey());
        return new Selfie(content, imageType(content));
    }

    /**
     * Opens the wallet, then records the approval. Under the row lock, so two admins cannot open two
     * wallets; if account-service fails, nothing changes here and approving again is safe.
     */
    /** Audited (#131): a success in the approval's transaction, a failure on its own. */
    public Signup approve(UUID signupId, String admin) {
        try {
            return tx.execute(status -> {
                Signup signup = lockForReview(signupId, "approve");
                UUID wallet = accounts.openWallet(signup.getFullName(), signup.getPhoneNumber(), signup.getAuthUserId());
                signup.approve(wallet, admin, clock.instant());
                audit.succeeded(admin, "KYC_APPROVE", signupId.toString(), "wallet " + wallet);
                log.info("Sign-up {} approved by {}; wallet {} opened", signup.getId(), admin, wallet);
                return signup;
            });
        } catch (RuntimeException e) {
            audit.failed(admin, "KYC_APPROVE", signupId.toString(), e);
            throw e;
        }
    }

    public Signup reject(UUID signupId, String reason, String admin) {
        try {
            return tx.execute(status -> {
                Signup signup = lockForReview(signupId, "reject");
                signup.reject(reason.strip(), admin, clock.instant());
                audit.succeeded(admin, "KYC_REJECT", signupId.toString(), "reason: " + reason.strip());
                log.info("Sign-up {} rejected by {}", signup.getId(), admin);
                return signup;
            });
        } catch (RuntimeException e) {
            audit.failed(admin, "KYC_REJECT", signupId.toString(), e);
            throw e;
        }
    }

    private Signup lockForReview(UUID signupId, String action) {
        Signup signup = signups.findByIdForUpdate(signupId)
                .orElseThrow(() -> new PayLinkException(ErrorCode.SIGNUP_NOT_FOUND));
        requireStep(signup, action, SignupStatus.KYC_SUBMITTED);
        return signup;
    }

    /** Age and selfie rules Bean Validation cannot express. Every failure is reported at once. */
    private String checkDetails(LocalDate dateOfBirth, byte[] selfie) {
        List<Map<String, String>> errors = new ArrayList<>();
        LocalDate today = LocalDate.now(clock.withZone(GHANA));
        if (dateOfBirth.isBefore(EARLIEST_BIRTH)) {
            errors.add(error("dateOfBirth", "must be on or after 1900-01-01"));
        } else if (dateOfBirth.plusYears(MIN_AGE).isAfter(today)) {
            errors.add(error("dateOfBirth", "must be " + MIN_AGE + " or older"));
        }
        String extension = imageType(selfie);
        if (selfie.length > MAX_SELFIE_BYTES) {
            errors.add(error("selfie", "must be at most 2 MB"));
        } else if (extension == null) {
            errors.add(error("selfie", "must be a JPEG or PNG image"));
        }
        if (!errors.isEmpty()) {
            throw new PayLinkException(ErrorCode.VALIDATION_FAILED, "One or more fields are invalid")
                    .withProperty("errors", errors);
        }
        return extension;
    }

    /** By the file's first bytes, not its name or declared type. */
    static String imageType(byte[] content) {
        if (content.length >= 3 && (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8 && (content[2] & 0xFF) == 0xFF) {
            return "jpg";
        }
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
        if (content.length >= png.length && java.util.Arrays.equals(content, 0, png.length, png, 0, png.length)) {
            return "png";
        }
        return null;
    }

    private static Map<String, String> error(String field, String message) {
        return Map.of("field", field, "message", message);
    }

    private static void requireStep(Signup signup, String action, SignupStatus... allowed) {
        if (!signup.statusIsOneOf(allowed)) {
            throw new PayLinkException(ErrorCode.ONBOARDING_STEP_NOT_ALLOWED,
                    "Cannot " + action + " while the sign-up is " + signup.getStatus() + ".")
                    .withProperty("status", signup.getStatus().name());
        }
    }
}
