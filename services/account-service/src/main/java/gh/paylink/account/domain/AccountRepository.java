package gh.paylink.account.domain;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AccountRepository extends JpaRepository<Account, UUID> {

    /** The login that owns this account, if the account exists and has one. */
    @Query("select c.authUserId from Account a join Customer c on c.id = a.customerId where a.id = :id")
    Optional<UUID> findOwnerAuthUserId(@Param("id") UUID accountId);

    /** {@code SELECT … FOR UPDATE}: holds the row until the transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id")
    Optional<Account> findByIdForUpdate(@Param("id") UUID id);
}
