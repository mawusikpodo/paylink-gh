package gh.paylink.onboarding.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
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

    private void requireStatus(SignupStatus expected) {
        if (status != expected) {
            throw new IllegalStateException("Sign-up " + id + " is " + status + ", not " + expected);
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

    @Override
    public String toString() {
        return "Signup[id=" + id + ", status=" + status + "]";
    }
}
