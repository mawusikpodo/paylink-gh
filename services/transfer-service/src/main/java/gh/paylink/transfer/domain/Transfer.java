package gh.paylink.transfer.domain;

import gh.paylink.common.ErrorCode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.AfterDomainEventPublication;
import org.springframework.data.domain.DomainEvents;

/**
 * A request to move money. Its status changes only through {@link #moveTo} and {@link #fail}.
 *
 * <p>Creation and every status change record a {@link TransferStatusChanged}. Spring Data publishes
 * them when the transfer is saved, inside the save's transaction, and {@code OutboxWriter} stores each
 * as an outbox row there (#56). So a status cannot change in the database without its event.
 */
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

    /** The rail's own id for the payout, once the rail has it. */
    @Column(name = "rail_reference")
    private String railReference;

    /** Why the rail failed the payout, for a REVERSED transfer. */
    @Column(name = "rail_reason")
    private String railReason;

    /** Set when reconciliation could not settle it and an admin must look (#58). Not a status. */
    @Column(name = "flagged_at")
    private Instant flaggedAt;

    @Column(name = "flag_reason")
    private String flagReason;

    @Version
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Status changes not yet saved; published and cleared by the repository's save. */
    @Transient
    private final transient List<TransferStatusChanged> events = new ArrayList<>();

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
        record(null);
    }

    public static Transfer walletToWallet(UUID source, UUID destination, BigDecimal amount, String narration) {
        if (source.equals(destination)) {
            throw new IllegalArgumentException("Source and destination must differ");
        }
        return new Transfer(source, destination.toString(), TransferType.WALLET, amount, narration);
    }

    /** A payout to a MoMo number, {@code +233} followed by nine digits. */
    public static Transfer toMomo(UUID source, String msisdn, BigDecimal amount, String narration) {
        if (!msisdn.matches("\\+233[0-9]{9}")) {
            throw new IllegalArgumentException("Not a Ghana MoMo number: " + msisdn);
        }
        return new Transfer(source, msisdn, TransferType.MOMO, amount, narration);
    }

    /** A transfer to a bank account, stored as {@code bankCode:accountNumber}. */
    public static Transfer toBank(UUID source, String bankCode, String accountNumber, BigDecimal amount,
                                  String narration) {
        if (!bankCode.matches("[0-9]{6}") || !accountNumber.matches("[0-9]{10,16}")) {
            throw new IllegalArgumentException("Not a bank account: " + bankCode + " " + accountNumber);
        }
        return new Transfer(source, bankDestination(bankCode, accountNumber), TransferType.BANK, amount, narration);
    }

    public static String bankDestination(String bankCode, String accountNumber) {
        return bankCode + ":" + accountNumber;
    }

    /** For a BANK transfer: the bank code and the account number. */
    public String[] bankAccount() {
        if (type != TransferType.BANK) {
            throw new IllegalStateException("Transfer " + id + " is not a bank transfer");
        }
        return destination.split(":", 2);
    }

    /** DEBITED to SENT: the rail accepted the payout under {@code railReference}. */
    public void sentToRail(String railReference) {
        transition(TransferStatus.SENT);
        this.railReference = railReference;
    }

    /** The rail paid out. A result may arrive before the reply to the send: DEBITED passes through SENT. */
    public void completeOnRail(String railReference) {
        if (status == TransferStatus.DEBITED) {
            transition(TransferStatus.SENT);
        }
        transition(TransferStatus.COMPLETED);
        if (this.railReference == null) {
            this.railReference = railReference;
        }
    }

    /** The rail refused or failed the payout, and the debit was reversed. */
    public void reverse(String reason) {
        transition(TransferStatus.REVERSED);
        this.railReason = Objects.requireNonNull(reason, "reason");
    }

    /**
     * Marks an unfinished transfer for an admin (#58): reconciliation leaves it alone from now on. Its
     * status does not change, so no money moves and no event is recorded.
     */
    public void flag(String reason, Instant at) {
        if (status.isTerminal()) {
            throw new IllegalStateException("Transfer " + id + " is " + status + ": nothing to flag");
        }
        if (flaggedAt == null) {
            this.flaggedAt = Objects.requireNonNull(at, "at");
            this.flagReason = Objects.requireNonNull(reason, "reason");
        }
    }

    public boolean isFlagged() {
        return flaggedAt != null;
    }

    public Instant getFlaggedAt() {
        return flaggedAt;
    }

    public String getFlagReason() {
        return flagReason;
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
        TransferStatus previous = status;
        status = target;
        updatedAt = Instant.now();
        record(previous);
    }

    private void record(@Nullable TransferStatus previous) {
        UUID destinationAccount = type == TransferType.WALLET ? UUID.fromString(destination) : null;
        events.add(new TransferStatusChanged(UUID.randomUUID(), id, type, status, previous, sourceAccountId,
                destinationAccount, amount, currency, updatedAt));
    }

    /** The status changes since the last save, oldest first. */
    @DomainEvents
    Collection<TransferStatusChanged> domainEvents() {
        return List.copyOf(events);
    }

    @AfterDomainEventPublication
    void clearDomainEvents() {
        events.clear();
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

    public String getRailReference() {
        return railReference;
    }

    public String getRailReason() {
        return railReason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
