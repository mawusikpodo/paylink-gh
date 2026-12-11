package gh.paylink.account.domain;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, Long> {

    List<LedgerEntry> findByTransferIdAndPostingType(UUID transferId, PostingType postingType);

    /** OFFSET paging on purpose; Phase 7 replaces it with keyset paging and measures the gain. */
    Page<LedgerEntry> findByAccountId(UUID accountId, Pageable pageable);
}
