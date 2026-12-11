package gh.paylink.transfer.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import gh.paylink.common.correlation.CorrelationId;
import gh.paylink.common.correlation.CorrelationIdInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ServiceTokenConfigTest {

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    /** Hop 6 in the design note: the token request carries the request's correlation ID too. */
    @Test
    void tokenRequestCarriesTheCorrelationId() {
        RestClient.Builder builder = RestClient.builder().requestInterceptor(new CorrelationIdInterceptor());
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = ServiceTokenConfig.tokenClient(builder);
        server.expect(requestTo("http://auth.test/oauth2/token"))
                .andExpect(header(CorrelationId.HEADER, "req-42"))
                .andRespond(withSuccess("""
                        {"access_token": "abc", "token_type": "Bearer", "expires_in": 900, "scope": "internal.postings"}""",
                        MediaType.APPLICATION_JSON));
        MDC.put(CorrelationId.MDC_KEY, "req-42");

        var response = client.getTokenResponse(new OAuth2ClientCredentialsGrantRequest(ClientRegistration
                .withRegistrationId(ServiceTokenConfig.REGISTRATION)
                .clientId("transfer-service")
                .clientSecret("secret")
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope("internal.postings")
                .tokenUri("http://auth.test/oauth2/token")
                .build()));

        server.verify();
        assertThat(response.getAccessToken().getTokenValue()).isEqualTo("abc");
    }
}
