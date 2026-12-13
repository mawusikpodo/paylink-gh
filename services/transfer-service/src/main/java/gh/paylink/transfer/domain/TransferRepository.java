package gh.paylink.transfer.domain;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransferRepository extends JpaRepository<Transfer, UUID> {

    /** Transfers out of or into an account. OFFSET paging on purpose until Phase 7. */
    Page<Transfer> findBySourceAccountIdOrDestination(UUID sourceAccountId, String destination, Pageable pageable);

    /** Bank transfers waiting for GhIPSS's result, the longest-waiting first (#54). */
    @Query(value = "SELECT id FROM transfer WHERE type = 'BANK' AND status = 'SENT' ORDER BY updated_at LIMIT :limit",
            nativeQuery = true)
    List<UUID> findSentBankTransfers(@Param("limit") int limit);

    /** Unflagged transfers in {@code status} since before {@code before}, the longest-waiting first (#58). */
    @Query(value = """
            SELECT id FROM transfer
            WHERE status = :status AND updated_at < :before AND flagged_at IS NULL
            ORDER BY updated_at LIMIT :limit""", nativeQuery = true)
    List<UUID> findStuck(@Param("status") String status, @Param("before") java.time.Instant before,
                         @Param("limit") int limit);

    /** Rail transfers of one type left DEBITED since before {@code before}: the rail was not reached (#55). */
    @Query(value = """
            SELECT id FROM transfer
            WHERE type = :type AND status = 'DEBITED' AND updated_at < :before
            ORDER BY updated_at LIMIT :limit""", nativeQuery = true)
    List<UUID> findDebited(@Param("type") String type, @Param("before") java.time.Instant before,
                           @Param("limit") int limit);
}
