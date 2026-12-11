package gh.paylink.onboarding.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willReturn;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.onboarding.IntegrationTest;
import gh.paylink.onboarding.client.AuthClient;
import gh.paylink.onboarding.domain.SignupRepository;
import gh.paylink.onboarding.domain.SignupStatus;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** auth-service failing during verify: the sign-up is untouched, so the same code works on retry. */
class AuthServiceDownIT extends IntegrationTest {

    @MockitoBean
    private AuthClient auth;

    @Autowired
    private SignupService service;

    @Autowired
    private SignupRepository signups;

    @Test
    void theSameCodeWorksOnceAuthServiceIsBack() {
        UUID id = service.start("Ama Mensah", newPhoneNumber()).getId();
        String code = sentCodes.codeFor(id);
        given(auth.createCustomer(any(), any()))
                .willThrow(new PayLinkException(ErrorCode.SERVICE_UNAVAILABLE, "down"));

        assertThatThrownBy(() -> service.verify(id, code, "correct-horse-battery"))
                .isInstanceOfSatisfying(PayLinkException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.SERVICE_UNAVAILABLE));
        assertThat(signups.findById(id).orElseThrow())
                .satisfies(s -> assertThat(s.getStatus()).isEqualTo(SignupStatus.PENDING_OTP))
                .satisfies(s -> assertThat(s.getOtpAttempts()).isZero());

        UUID login = UUID.randomUUID();
        willReturn(login).given(auth).createCustomer(any(), any());
        assertThat(service.verify(id, code, "correct-horse-battery").getAuthUserId()).isEqualTo(login);
    }
}
