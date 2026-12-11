package gh.paylink.onboarding.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * One sign-up, from the one-time code to approval. Holds the code only as its HMAC. {@link #toString}
 * names no personal data, so a sign-up is safe to log.
 */
@Entity
@Table(name = "signup")
public class Signup {

    @Id
    private UUID id;

    @Column(name = "full_name", nullable = false)
    private String fullName;

    @Column(name = "phone_number", nullable = false)
    private String phoneNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SignupStatus status;

    @Column(name = "otp_hash", nullable = false)
    private String otpHash;

    @Column(name = "otp_expires_at", nullable = false)
    private Instant otpExpiresAt;

    @Column(name = "otp_attempts", nullable = false)
    private int otpAttempts;

    @Column(name = "auth_user_id")
    private UUID authUserId;

    @Column(name = "ghana_card_number")
    private String ghanaCardNumber;

    @Column(name = "date_of_birth")
    private LocalDate dateOfBirth;

    @Column(name = "selfie_key")
    private String selfieKey;

    @Column(name = "kyc_submitted_at")
    private Instant kycSubmittedAt;

    @Column(name = "reviewed_by")
    private String reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "rejection_reason")
    private String rejectionReason;

    @Column(name = "wallet_id")
    private UUID walletId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Signup() {
    }

    /** {@code otpHash} is bound to {@code id} (see {@code OtpCodes}), so the id is chosen first. */
    public Signup(UUID id, String fullName, String phoneNumber, String otpHash, Instant now, Instant otpExpiresAt) {
        this.id = Objects.requireNonNull(id);
        this.fullName = Objects.requireNonNull(fullName);
        this.phoneNumber = Objects.requireNonNull(phoneNumber);
        this.status = SignupStatus.PENDING_OTP;
        this.otpHash = Objects.requireNonNull(otpHash);
        this.otpExpiresAt = Objects.requireNonNull(otpExpiresAt);
        this.createdAt = now;
        this.updatedAt = now;
    }

    public boolean codeExpired(Instant now) {
        return !now.isBefore(otpExpiresAt);
    }

    /** Counts a wrong code; the {@code maxAttempts}th locks the sign-up. Returns the attempts left. */
    public int recordWrongCode(int maxAttempts, Instant now) {
        requireStatus(SignupStatus.PENDING_OTP);
        otpAttempts++;
        if (otpAttempts >= maxAttempts) {
            status = SignupStatus.LOCKED;
        }
        updatedAt = now;
        return Math.max(0, maxAttempts - otpAttempts);
    }

    public void phoneVerified(UUID authUserId, Instant now) {
        requireStatus(SignupStatus.PENDING_OTP);
        this.authUserId = Objects.requireNonNull(authUserId);
        this.status = SignupStatus.PHONE_VERIFIED;
        this.updatedAt = now;
    }

    /** First submission after the phone is verified, or a new one after a rejection. */
    public void submitKyc(String ghanaCardNumber, LocalDate dateOfBirth, String selfieKey, Instant now) {
        requireStatus(SignupStatus.PHONE_VERIFIED, SignupStatus.REJECTED);
        this.ghanaCardNumber = Objects.requireNonNull(ghanaCardNumber);
        this.dateOfBirth = Objects.requireNonNull(dateOfBirth);
        this.selfieKey = Objects.requireNonNull(selfieKey);
        this.kycSubmittedAt = now;
        this.rejectionReason = null;
        this.reviewedBy = null;
        this.reviewedAt = null;
        this.status = SignupStatus.KYC_SUBMITTED;
        this.updatedAt = now;
    }

    public void approve(UUID walletId, String admin, Instant now) {
        requireStatus(SignupStatus.KYC_SUBMITTED);
        this.walletId = Objects.requireNonNull(walletId);
        review(admin, now);
        this.status = SignupStatus.APPROVED;
    }

    public void reject(String reason, String admin, Instant now) {
        requireStatus(SignupStatus.KYC_SUBMITTED);
        this.rejectionReason = Objects.requireNonNull(reason);
        review(admin, now);
        this.status = SignupStatus.REJECTED;
    }

    private void review(String admin, Instant now) {
        this.reviewedBy = Objects.requireNonNull(admin);
        this.reviewedAt = now;
        this.updatedAt = now;
    }

    public boolean statusIsOneOf(SignupStatus... allowed) {
        return java.util.Arrays.asList(allowed).contains(status);
    }

    private void requireStatus(SignupStatus... allowed) {
        if (!statusIsOneOf(allowed)) {
            throw new IllegalStateException("Sign-up " + id + " is " + status + ", not one of "
                    + java.util.Arrays.toString(allowed));
        }
    }

    public UUID getId() {
        return id;
    }

    public String getFullName() {
        return fullName;
    }

    public String getPhoneNumber() {
        return phoneNumber;
    }

    public SignupStatus getStatus() {
        return status;
    }

    public String getOtpHash() {
        return otpHash;
    }

    public Instant getOtpExpiresAt() {
        return otpExpiresAt;
    }

    public int getOtpAttempts() {
        return otpAttempts;
    }

    public UUID getAuthUserId() {
        return authUserId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getGhanaCardNumber() {
        return ghanaCardNumber;
    }

    public LocalDate getDateOfBirth() {
        return dateOfBirth;
    }

    public String getSelfieKey() {
        return selfieKey;
    }

    public Instant getKycSubmittedAt() {
        return kycSubmittedAt;
    }

    public String getReviewedBy() {
        return reviewedBy;
    }

    public Instant getReviewedAt() {
        return reviewedAt;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }

    public UUID getWalletId() {
        return walletId;
    }

    @Override
    public String toString() {
        return "Signup[id=" + id + ", status=" + status + "]";
    }
}
