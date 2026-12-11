package gh.paylink.onboarding.domain;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SignupRepository extends JpaRepository<Signup, UUID> {

    /** Row lock: a sign-up's code checks run one at a time, so parallel guesses cannot exceed the limit. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Signup s where s.id = :id")
    Optional<Signup> findByIdForUpdate(@Param("id") UUID id);

    Optional<Signup> findByAuthUserId(UUID authUserId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Signup s where s.authUserId = :authUserId")
    Optional<Signup> findByAuthUserIdForUpdate(@Param("authUserId") UUID authUserId);

    /** The admin review queue: oldest submission first. */
    Page<Signup> findByStatusOrderByKycSubmittedAtAscCreatedAtAsc(SignupStatus status, Pageable page);

    /** Whether another sign-up waiting for review or approved holds this card. */
    @Query("""
            select count(s) > 0 from Signup s
            where s.ghanaCardNumber = :card and s.id <> :id
              and s.status in (gh.paylink.onboarding.domain.SignupStatus.KYC_SUBMITTED,
                               gh.paylink.onboarding.domain.SignupStatus.APPROVED)""")
    boolean cardHeldByAnother(@Param("card") String ghanaCardNumber, @Param("id") UUID signupId);

    /** When codes were sent to a number since {@code since}, oldest first. */
    @Query("select s.createdAt from Signup s where s.phoneNumber = :phone and s.createdAt > :since order by s.createdAt")
    List<Instant> codesSentSince(@Param("phone") String phoneNumber, @Param("since") Instant since);
}
