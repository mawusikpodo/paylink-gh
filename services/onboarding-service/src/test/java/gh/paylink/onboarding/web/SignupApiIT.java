package gh.paylink.onboarding.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import gh.paylink.onboarding.IntegrationTest;
import gh.paylink.onboarding.domain.SignupRepository;
import gh.paylink.onboarding.domain.SignupStatus;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** #27 over HTTP, without a token, against real Postgres and auth-service. */
@AutoConfigureMockMvc
class SignupApiIT extends IntegrationTest {

    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private SignupRepository signups;

    @Test
    void signUpThenTheRightCodeCreatesALogin() {
        MvcTestResult started = start("Ama Mensah", newPhoneNumber());
        assertThat(started).hasStatus(202).bodyJson()
                .hasPathSatisfying("$.codeExpiresAt", v -> v.assertThat().isNotNull());
        UUID id = signupId(started);
        assertThat(started.getResponse().getHeader("Location")).isEqualTo("/onboarding/signups/" + id);

        assertThat(verify(id, sentCodes.codeFor(id))).hasStatus(201).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("PHONE_VERIFIED"))
                .hasPathSatisfying("$.userId", v -> v.assertThat().isNotNull());
        assertThat(signups.findById(id).orElseThrow().getAuthUserId()).isNotNull();
    }

    @Test
    void onlyAKeyedHashOfTheCodeIsStored() {
        UUID id = signupId(start("Ama Mensah", newPhoneNumber()));
        String stored = signups.findById(id).orElseThrow().getOtpHash();

        assertThat(stored).hasSize(64).doesNotContain(sentCodes.codeFor(id));
    }

    @Test
    void aWrongCodeSaysHowManyTriesAreLeft() {
        UUID id = signupId(start("Ama Mensah", newPhoneNumber()));

        assertThat(verify(id, sentCodes.wrongCodeFor(id))).hasStatus(422).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("OTP_INVALID"))
                .hasPathSatisfying("$.attemptsLeft", v -> v.assertThat().asNumber().isEqualTo(4));
    }

    @Test
    void theFifthWrongCodeLocksEvenTheRightOne() {
        UUID id = signupId(start("Ama Mensah", newPhoneNumber()));
        for (int i = 0; i < 4; i++) {
            assertThat(verify(id, sentCodes.wrongCodeFor(id))).hasStatus(422);
        }
        assertThat(verify(id, sentCodes.wrongCodeFor(id))).hasStatus(423).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("OTP_LOCKED"));

        assertThat(verify(id, sentCodes.codeFor(id))).hasStatus(423);
        assertThat(signups.findById(id).orElseThrow().getStatus()).isEqualTo(SignupStatus.LOCKED);
    }

    @Test
    void aCodeExpiresAfterFiveMinutes() {
        UUID id = signupId(start("Ama Mensah", newPhoneNumber()));
        clock.advance(Duration.ofMinutes(5));

        assertThat(verify(id, sentCodes.codeFor(id))).hasStatus(410).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("OTP_EXPIRED"));
    }

    @Test
    void aNumberGetsOneCodeAMinute() {
        String phone = newPhoneNumber();
        assertThat(start("Ama Mensah", phone)).hasStatus(202);

        assertThat(start("Ama Mensah", phone)).hasStatus(429).hasHeader("Retry-After", "60").bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("RATE_LIMITED"));

        clock.advance(Duration.ofSeconds(61));
        assertThat(start("Ama Mensah", phone)).hasStatus(202);
    }

    @Test
    void aNumberGetsFiveCodesADay() {
        String phone = newPhoneNumber();
        for (int i = 0; i < 5; i++) {
            assertThat(start("Ama Mensah", phone)).hasStatus(202);
            clock.advance(Duration.ofMinutes(2));
        }
        assertThat(start("Ama Mensah", phone)).hasStatus(429);

        clock.advance(Duration.ofDays(1));
        assertThat(start("Ama Mensah", phone)).hasStatus(202);
    }

    @Test
    void aNumberThatAlreadyHasALoginIsToldAfterTheCode() {
        String phone = newPhoneNumber();
        UUID first = signupId(start("Ama Mensah", phone));
        assertThat(verify(first, sentCodes.codeFor(first))).hasStatus(201);
        clock.advance(Duration.ofMinutes(2));

        MvcTestResult again = start("Ama Mensah", phone);
        assertThat(again).as("sign-up does not reveal that the number is registered").hasStatus(202);
        UUID second = signupId(again);
        assertThat(verify(second, sentCodes.codeFor(second))).hasStatus(409).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("CUSTOMER_ALREADY_EXISTS"));
    }

    @Test
    void aVerifiedSignupCannotBeVerifiedAgain() {
        UUID id = signupId(start("Ama Mensah", newPhoneNumber()));
        assertThat(verify(id, sentCodes.codeFor(id))).hasStatus(201);

        assertThat(verify(id, sentCodes.codeFor(id))).hasStatus(409).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("SIGNUP_ALREADY_COMPLETED"));
    }

    @Test
    void anUnknownSignupIsNotFound() {
        assertThat(verify(UUID.randomUUID(), "123456")).hasStatus(404).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("SIGNUP_NOT_FOUND"));
    }

    @Test
    void invalidRequestsListEveryField() {
        assertThat(post("/onboarding/signups", """
                {"fullName": "A", "phoneNumber": "0241234567"}""")).hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray()
                        .containsExactlyInAnyOrder("fullName", "phoneNumber"));
        assertThat(post("/onboarding/signups/" + UUID.randomUUID() + "/verify", """
                {"code": "12345", "password": "short"}""")).hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray()
                        .containsExactlyInAnyOrder("code", "password"));
    }

    @Test
    void otherPathsNeedAToken() {
        assertThat(mvc.get().uri("/onboarding/signups/" + UUID.randomUUID()).exchange()).hasStatus(401);
    }

    /** Keeps docs/api/onboarding-service.yaml in step with the code; CI fails if it is not committed. */
    @Test
    void exportOpenApiSpec() throws Exception {
        MvcTestResult spec = mvc.get().uri("/v3/api-docs.yaml").exchange();
        assertThat(spec).hasStatusOk();
        String yaml = spec.getResponse().getContentAsString(StandardCharsets.UTF_8)
                .replaceAll("(?m)^servers:\\n(?:[ -].*\\n)*", "");
        assertThat(yaml).contains("/onboarding/signups/{id}/verify", "bearerToken");
        Files.writeString(Path.of("../../docs/api/onboarding-service.yaml"), yaml, StandardCharsets.UTF_8);
    }

    private MvcTestResult start(String fullName, String phone) {
        return post("/onboarding/signups", """
                {"fullName": "%s", "phoneNumber": "%s"}""".formatted(fullName, phone));
    }

    private MvcTestResult verify(UUID id, String code) {
        return post("/onboarding/signups/" + id + "/verify", """
                {"code": "%s", "password": "%s"}""".formatted(code, PASSWORD));
    }

    private MvcTestResult post(String uri, String json) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private static UUID signupId(MvcTestResult result) {
        try {
            return UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.signupId"));
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
