package gh.paylink.onboarding.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.onboarding.IntegrationTest;
import gh.paylink.onboarding.domain.SignupRepository;
import gh.paylink.onboarding.domain.SignupStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SignupServiceIT extends IntegrationTest {

    @Autowired
    private SignupService service;

    @Autowired
    private SignupRepository signups;

    /** The row lock is what stops a burst of guesses from getting more than 5 tries. */
    @Test
    void twentyParallelGuessesGetExactlyFiveTries() throws Exception {
        UUID id = service.start("Ama Mensah", newPhoneNumber()).getId();
        String wrong = sentCodes.wrongCodeFor(id);

        List<Callable<ErrorCode>> guesses = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            guesses.add(() -> catchThrowableOfType(PayLinkException.class,
                    () -> service.verify(id, wrong, "correct-horse-battery")).code());
        }
        List<ErrorCode> outcomes = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            for (Future<ErrorCode> f : pool.invokeAll(guesses)) {
                outcomes.add(f.get());
            }
        }

        assertThat(outcomes).filteredOn(ErrorCode.OTP_INVALID::equals).hasSize(4);
        assertThat(outcomes).filteredOn(ErrorCode.OTP_LOCKED::equals).hasSize(16);
        assertThat(signups.findById(id).orElseThrow())
                .satisfies(s -> assertThat(s.getOtpAttempts()).isEqualTo(5))
                .satisfies(s -> assertThat(s.getStatus()).isEqualTo(SignupStatus.LOCKED));
    }
}
