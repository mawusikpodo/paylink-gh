package gh.paylink.transfer.domain;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TransferRepository extends JpaRepository<Transfer, UUID> {

    /** Transfers out of or into an account. OFFSET paging on purpose until Phase 7. */
    Page<Transfer> findBySourceAccountIdOrDestination(UUID sourceAccountId, String destination, Pageable pageable);
}
