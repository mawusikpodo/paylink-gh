package gh.paylink.onboarding.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import gh.paylink.onboarding.IntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** #28: a whole onboarding, failures included, writes no personal data to the logs. */
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class PersonalDataLogIT extends IntegrationTest {

    @Autowired
    private MockMvcTester mvc;

    @Test
    void noNamePhoneCardOrBirthDateIsLogged(CapturedOutput output) throws Exception {
        String name = "Efua Quarshie-Danquah";
        String phone = newPhoneNumber();
        String card = newGhanaCard();
        String birth = "1979-11-08";

        // Sign-up, a wrong code, then the right one: over HTTP, so request handling is in the logs too.
        String started = mvc.post().uri("/onboarding/signups").contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\": \"%s\", \"phoneNumber\": \"%s\"}".formatted(name, phone))
                .exchange().getResponse().getContentAsString();
        UUID signup = UUID.fromString(JsonPath.read(started, "$.signupId"));
        verify(signup, sentCodes.wrongCodeFor(signup));
        UUID login = UUID.fromString(JsonPath.read(verify(signup, sentCodes.codeFor(signup)), "$.userId"));
        String customer = TOKENS.customer(login);

        // KYC: an invalid attempt, a valid one, the same card from someone else, then a rejection and approval.
        kyc(customer, card, "2020-01-01", "not an image".getBytes());
        kyc(customer, card, birth, KycApiIT.JPEG);
        kyc(TOKENS.customer(verifiedCustomer("Someone Else", newPhoneNumber())), card, birth, KycApiIT.JPEG);
        String admin = TOKENS.admin(UUID.randomUUID());
        mvc.post().uri("/onboarding/signups/" + signup + "/reject").header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\": \"Card photo unclear\"}").exchange();
        kyc(customer, card, birth, KycApiIT.PNG);
        assertThat(mvc.post().uri("/onboarding/signups/" + signup + "/approve")
                .header("Authorization", "Bearer " + admin).exchange()).hasStatusOk();

        assertThat(output.getAll())
                .as("the flow ran and logged")
                .contains("Sign-up " + signup + " approved")
                .doesNotContain(name, "Quarshie", phone, phone.substring(4), card, birth, "1979");
    }

    private String verify(UUID signup, String code) throws Exception {
        return mvc.post().uri("/onboarding/signups/" + signup + "/verify").contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\": \"%s\", \"password\": \"correct-horse-battery\"}".formatted(code))
                .exchange().getResponse().getContentAsString();
    }

    private void kyc(String token, String card, String birth, byte[] selfie) {
        mvc.post().uri("/onboarding/kyc").header("Authorization", "Bearer " + token).multipart()
                .file("selfie", selfie).param("ghanaCardNumber", card).param("dateOfBirth", birth).exchange();
    }
}
