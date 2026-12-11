package gh.paylink.account.domain;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A GHS account. Its balance changes only through {@link #debit} and {@link #credit}, which the
 * posting service calls while holding a row lock, together with writing the matching ledger entries.
 */
@Entity
@Table(name = "account")
public class Account {

    /** The seeded system account that test money comes from (see V2__system_accounts.sql). */
    public static final UUID FUNDING_ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Id
    private UUID id;

    @Column(name = "customer_id")
    private UUID customerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccountType type;

    private String name;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccountStatus status;

    @Column(name = "available_balance", nullable = false, precision = 19, scale = 2)
    private BigDecimal availableBalance;

    @Version
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Account() {
    }

    private Account(UUID customerId, AccountType type, String name) {
        Instant now = Instant.now();
        this.id = UUID.randomUUID();
        this.customerId = customerId;
        this.type = type;
        this.name = name;
        this.currency = Money.CURRENCY;
        this.status = AccountStatus.ACTIVE;
        this.availableBalance = BigDecimal.ZERO.setScale(Money.SCALE);
        this.createdAt = now;
        this.updatedAt = now;
    }

    public static Account openWallet(UUID customerId) {
        return new Account(Objects.requireNonNull(customerId, "customerId"), AccountType.WALLET, null);
    }

    public static Account openSystem(String name) {
        return new Account(null, AccountType.SYSTEM, Objects.requireNonNull(name, "name"));
    }

    /** Takes {@code amount} out of this account and returns the new balance. */
    public BigDecimal debit(BigDecimal amount) {
        BigDecimal value = Money.requirePositive(amount);
        requireActive();
        if (type == AccountType.WALLET && availableBalance.compareTo(value) < 0) {
            throw new PayLinkException(ErrorCode.INSUFFICIENT_FUNDS,
                    "Account " + id + " cannot be debited " + value + " " + currency);
        }
        availableBalance = availableBalance.subtract(value);
        updatedAt = Instant.now();
        return availableBalance;
    }

    /** Adds {@code amount} to this account and returns the new balance. */
    public BigDecimal credit(BigDecimal amount) {
        BigDecimal value = Money.requirePositive(amount);
        requireActive();
        availableBalance = availableBalance.add(value);
        updatedAt = Instant.now();
        return availableBalance;
    }

    public void freeze() {
        status = AccountStatus.FROZEN;
        updatedAt = Instant.now();
    }

    private void requireActive() {
        if (status != AccountStatus.ACTIVE) {
            throw new PayLinkException(ErrorCode.ACCOUNT_NOT_ACTIVE, "Account " + id + " is " + status);
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public AccountType getType() {
        return type;
    }

    public String getName() {
        return name;
    }

    public String getCurrency() {
        return currency;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public BigDecimal getAvailableBalance() {
        return availableBalance;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
