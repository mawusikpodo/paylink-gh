package gh.paylink.transfer.domain;

import gh.paylink.common.ErrorCode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A request to move money. Its status changes only through {@link #moveTo} and {@link #fail}. */
@Entity
@Table(name = "transfer")
public class Transfer {

    @Id
    private UUID id;

    @Column(name = "source_account_id", nullable = false)
    private UUID sourceAccountId;

    @Column(nullable = false)
    private String destination;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransferType type;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransferStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "failure_reason")
    private ErrorCode failureReason;

    private String narration;

    @Version
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Transfer() {
    }

    private Transfer(UUID sourceAccountId, String destination, TransferType type, BigDecimal amount, String narration) {
        Instant now = Instant.now();
        this.id = UUID.randomUUID();
        this.sourceAccountId = Objects.requireNonNull(sourceAccountId, "sourceAccountId");
        this.destination = Objects.requireNonNull(destination, "destination");
        this.type = type;
        this.amount = amount.setScale(2, RoundingMode.UNNECESSARY);
        this.currency = "GHS";
        this.status = TransferStatus.PENDING;
        this.narration = narration;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public static Transfer walletToWallet(UUID source, UUID destination, BigDecimal amount, String narration) {
        if (source.equals(destination)) {
            throw new IllegalArgumentException("Source and destination must differ");
        }
        return new Transfer(source, destination.toString(), TransferType.WALLET, amount, narration);
    }

    public void moveTo(TransferStatus target) {
        if (target == TransferStatus.FAILED) {
            throw new IllegalArgumentException("Use fail(reason) to fail a transfer");
        }
        transition(target);
    }

    public void fail(ErrorCode reason) {
        transition(TransferStatus.FAILED);
        this.failureReason = Objects.requireNonNull(reason, "reason");
    }

    private void transition(TransferStatus target) {
        if (!status.canMoveTo(target)) {
            throw new IllegalTransitionException(id, status, target);
        }
        status = target;
        updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getSourceAccountId() {
        return sourceAccountId;
    }

    public String getDestination() {
        return destination;
    }

    public TransferType getType() {
        return type;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public TransferStatus getStatus() {
        return status;
    }

    public ErrorCode getFailureReason() {
        return failureReason;
    }

    public String getNarration() {
        return narration;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
