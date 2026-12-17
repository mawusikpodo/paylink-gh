package gh.paylink.onboarding.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import gh.paylink.onboarding.Containers;
import gh.paylink.onboarding.IntegrationTest;
import java.io.UnsupportedEncodingException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.client.RestClient;

/** #28 over HTTP: KYC by the customer, review by an ADMIN, the wallet opened in the real account-service. */
@AutoConfigureMockMvc
class KycApiIT extends IntegrationTest {

    static final byte[] JPEG = image((byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0);
    static final byte[] PNG = image((byte) 0x89, (byte) 'P', (byte) 'N', (byte) 'G', (byte) '\r', (byte) '\n', (byte) 0x1A, (byte) '\n');

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcClient audit;

    private final String admin = TOKENS.admin(UUID.randomUUID());

    @Test
    void approvalOpensAWalletTheCustomerOwns() throws Exception {
        UUID login = verifiedCustomer("Ama Mensah", newPhoneNumber());
        String ama = TOKENS.customer(login);
        assertThat(me(ama)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("PHONE_VERIFIED"))
                .hasPathSatisfying("$.walletId", v -> v.assertThat().isNull());

        MvcTestResult submitted = kyc(ama, newGhanaCard(), "1994-03-21", JPEG);
        assertThat(submitted).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("KYC_SUBMITTED"));
        UUID signup = UUID.fromString(JsonPath.read(body(submitted), "$.signupId"));

        assertThat(mvc.get().uri("/onboarding/signups?size=100").header("Authorization", "Bearer " + admin).exchange())
                .hasStatusOk().bodyJson()
                .hasPathSatisfying("$.items[*].signupId", v -> v.assertThat().asArray().contains(signup.toString()));
        MvcTestResult selfie = mvc.get().uri("/onboarding/signups/" + signup + "/selfie")
                .header("Authorization", "Bearer " + admin).exchange();
        assertThat(selfie).hasStatusOk().hasContentType(MediaType.IMAGE_JPEG).hasHeader("Cache-Control", "no-store");
        assertThat(selfie.getResponse().getContentAsByteArray()).isEqualTo(JPEG);

        MvcTestResult approved = decide(signup, "approve", null);
        assertThat(approved).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("APPROVED"))
                .hasPathSatisfying("$.reviewedBy", v -> v.assertThat().isNotNull());
        String wallet = JsonPath.read(body(approved), "$.walletId");

        assertThat(me(ama)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.walletId", v -> v.assertThat().isEqualTo(wallet));
        // The customer reads their new wallet in account-service with their own token.
        String account = RestClient.create(Containers.accountServiceUrl()).get().uri("/accounts/{id}", wallet)
                .header("Authorization", "Bearer " + ama).retrieve().body(String.class);
        assertThat(JsonPath.<String>read(account, "$.type")).isEqualTo("WALLET");
        assertThat(JsonPath.<String>read(account, "$.customer.fullName")).isEqualTo("Ama Mensah");
    }

    @Test
    void aRejectedCustomerSeesTheReasonAndCanSubmitAgain() throws Exception {
        String kofi = TOKENS.customer(verifiedCustomer("Kofi Boateng", newPhoneNumber()));
        String card = newGhanaCard();
        UUID signup = UUID.fromString(JsonPath.read(body(kyc(kofi, card, "1990-01-15", PNG)), "$.signupId"));

        assertThat(decide(signup, "reject", "{\"reason\": \"Blurred selfie\"}")).hasStatusOk();
        assertThat(me(kofi)).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("REJECTED"))
                .hasPathSatisfying("$.rejectionReason", v -> v.assertThat().isEqualTo("Blurred selfie"));

        assertThat(kyc(kofi, card, "1990-01-15", JPEG)).hasStatusOk();
        assertThat(decide(signup, "approve", null)).hasStatusOk();
    }

    @Test
    void underEighteensAndBadDetailsAreRefusedTogether() {
        String ama = TOKENS.customer(verifiedCustomer("Ama Mensah", newPhoneNumber()));
        // From the service's clock, which other tests move on.
        LocalDate today = LocalDate.ofInstant(clock.instant(), java.time.ZoneId.of("Africa/Accra"));
        String seventeen = today.minusYears(18).plusDays(1).toString();

        assertThat(kyc(ama, newGhanaCard(), seventeen, "not an image".getBytes())).hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray()
                        .containsExactlyInAnyOrder("dateOfBirth", "selfie"));
        assertThat(kyc(ama, "GHA-12345-0", "1994-03-21", JPEG)).hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray().containsExactly("ghanaCardNumber"));
        byte[] tooBig = Arrays.copyOf(JPEG, 2 * 1024 * 1024 + 1);
        assertThat(kyc(ama, newGhanaCard(), "1994-03-21", tooBig)).hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].message", v -> v.assertThat().asArray().containsExactly("must be at most 2 MB"));
        assertThat(me(ama)).bodyJson().hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("PHONE_VERIFIED"));
    }

    @Test
    void oneGhanaCardBelongsToOneCustomer() {
        String card = newGhanaCard();
        assertThat(kyc(TOKENS.customer(verifiedCustomer("Ama Mensah", newPhoneNumber())), card, "1994-03-21", JPEG))
                .hasStatusOk();

        assertThat(kyc(TOKENS.customer(verifiedCustomer("Yaw Asante", newPhoneNumber())), card, "1988-07-02", JPEG))
                .hasStatus(409).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("IDENTITY_ALREADY_REGISTERED"));
    }

    @Test
    void eachStepHappensOnce() throws Exception {
        String ama = TOKENS.customer(verifiedCustomer("Ama Mensah", newPhoneNumber()));
        UUID signup = UUID.fromString(JsonPath.read(body(kyc(ama, newGhanaCard(), "1994-03-21", JPEG)), "$.signupId"));

        assertThat(kyc(ama, newGhanaCard(), "1994-03-21", JPEG)).hasStatus(409).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("ONBOARDING_STEP_NOT_ALLOWED"))
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("KYC_SUBMITTED"));
        assertThat(decide(signup, "approve", null)).hasStatusOk();
        assertThat(decide(signup, "approve", null)).hasStatus(409);
        assertThat(decide(signup, "reject", "{\"reason\": \"x\"}")).hasStatus(409);
    }

    /** #131: who approved, when, and with which request; a refused second try is on record too. */
    @Test
    void anApprovalLeavesOneAuditRowAndARefusedRetryAnother() throws Exception {
        String ama = TOKENS.customer(verifiedCustomer("Ama Mensah", newPhoneNumber()));
        UUID signup = UUID.fromString(JsonPath.read(body(kyc(ama, newGhanaCard(), "1994-03-21", JPEG)), "$.signupId"));

        MvcTestResult approved = mvc.post().uri("/onboarding/signups/" + signup + "/approve")
                .header("Authorization", "Bearer " + admin).header("X-Correlation-Id", "audit-131-" + signup).exchange();
        assertThat(approved).hasStatusOk();
        String reviewer = JsonPath.read(body(approved), "$.reviewedBy");
        String wallet = JsonPath.read(body(approved), "$.walletId");

        var rows = audit.sql("SELECT actor, action, outcome, correlation_id, detail FROM audit_log WHERE target = ? ORDER BY id")
                .param(signup.toString()).query().listOfRows();
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).containsEntry("actor", reviewer).containsEntry("action", "KYC_APPROVE")
                .containsEntry("outcome", "SUCCEEDED").containsEntry("correlation_id", "audit-131-" + signup)
                .containsEntry("detail", "wallet " + wallet);

        assertThat(decide(signup, "approve", null)).hasStatus(409);
        var retry = audit.sql("SELECT outcome, detail FROM audit_log WHERE target = ? ORDER BY id")
                .param(signup.toString()).query().listOfRows();
        assertThat(retry).hasSize(2);
        assertThat(retry.getLast()).containsEntry("outcome", "FAILED");
        assertThat((String) retry.getLast().get("detail")).startsWith("ONBOARDING_STEP_NOT_ALLOWED: ");
    }

    @Test
    void customersAndAdminsStayInTheirLanes() {
        String ama = TOKENS.customer(verifiedCustomer("Ama Mensah", newPhoneNumber()));

        assertThat(mvc.get().uri("/onboarding/signups").header("Authorization", "Bearer " + ama).exchange()).hasStatus(403);
        assertThat(mvc.post().uri("/onboarding/signups/" + UUID.randomUUID() + "/approve")
                .header("Authorization", "Bearer " + ama).exchange()).hasStatus(403);
        assertThat(kyc(admin, newGhanaCard(), "1994-03-21", JPEG)).hasStatus(403);
        assertThat(mvc.get().uri("/onboarding/me").exchange()).hasStatus(401);
        assertThat(me(TOKENS.customer(UUID.randomUUID()))).hasStatus(404).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("SIGNUP_NOT_FOUND"));
    }

    private MvcTestResult kyc(String token, String card, String dateOfBirth, byte[] selfie) {
        return mvc.post().uri("/onboarding/kyc").header("Authorization", "Bearer " + token)
                .multipart()
                .file("selfie", selfie)
                .param("ghanaCardNumber", card)
                .param("dateOfBirth", dateOfBirth)
                .exchange();
    }

    private MvcTestResult me(String token) {
        return mvc.get().uri("/onboarding/me").header("Authorization", "Bearer " + token).exchange();
    }

    private MvcTestResult decide(UUID signup, String decision, String json) {
        var request = mvc.post().uri("/onboarding/signups/" + signup + "/" + decision).header("Authorization", "Bearer " + admin);
        if (json != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return request.exchange();
    }

    private static String body(MvcTestResult result) throws UnsupportedEncodingException {
        return result.getResponse().getContentAsString();
    }

    private static byte[] image(byte... header) {
        return Arrays.copyOf(header, 64);
    }
}
