package gh.paylink.transfer.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import au.com.dius.pact.consumer.MockServer;
import au.com.dius.pact.consumer.dsl.PactDslJsonBody;
import au.com.dius.pact.consumer.dsl.PactDslWithProvider;
import au.com.dius.pact.consumer.junit5.PactConsumerTestExt;
import au.com.dius.pact.consumer.junit5.PactTestFor;
import au.com.dius.pact.core.model.PactSpecVersion;
import au.com.dius.pact.core.model.V4Pact;
import au.com.dius.pact.core.model.annotations.Pact;
import gh.paylink.common.ErrorCode;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.client.RestClient;

/**
 * #80: what transfer-service needs from account-service, written down as a Pact. Each test runs the
 * real {@link AccountClient} against Pact's mock server; the interactions it used are written to
 * {@code services/account-service/src/test/resources/pacts/}, where account-service's build
 * verifies them (TransferServiceContractTest). Only fields AccountClient reads are in the contract,
 * so account-service may add fields freely and may not rename or drop these.
 *
 * <p>The provider states are shared strings: account-service sets up each one by its name.
 */
@ExtendWith(PactConsumerTestExt.class)
@PactTestFor(providerName = "account-service", pactVersion = PactSpecVersion.V4)
class AccountServicePactTest {

    static final UUID WALLET = UUID.fromString("6f0b2c1e-3d4a-4b5c-8d9e-0a1b2c3d4e5f");
    static final UUID MOMO_CLEARING = UUID.fromString("00000000-0000-0000-0000-000000000002");
    static final UUID TRANSFER = UUID.fromString("9e8d7c6b-5a49-4382-a716-1f0e2d3c4b5a");
    static final BigDecimal AMOUNT = new BigDecimal("50.00");

    private static final String CUSTOMER_TOKEN = "customer-token";
    private static final String SERVICE_TOKEN = "service-token";
    private static final String BEARER = "Bearer .+";
    private static final String TIMESTAMP = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z$";
    private static final String PROBLEM = "application/problem\\+json.*";

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    // Access checks: GET /accounts/{id}, as the customer (their own token is relayed)

    @Pact(consumer = "transfer-service")
    V4Pact ownersAccount(PactDslWithProvider builder) {
        return accountRead(builder, "the caller owns the account", "an owner reads their account", 200);
    }

    @Pact(consumer = "transfer-service")
    V4Pact someoneElsesAccount(PactDslWithProvider builder) {
        return accountRead(builder, "the account belongs to another customer", "a customer reads someone else's account",
                403);
    }

    @Pact(consumer = "transfer-service")
    V4Pact missingAccount(PactDslWithProvider builder) {
        // 403, not 404: a customer can't probe which account ids exist.
        return accountRead(builder, "the account does not exist", "a customer reads an account that does not exist",
                403);
    }

    @Test
    @PactTestFor(pactMethod = "ownersAccount")
    void anOwnerMaySendFromTheirAccount(MockServer server) {
        assertThat(asCustomer(server).callerCanRead(WALLET)).isTrue();
    }

    @Test
    @PactTestFor(pactMethod = "someoneElsesAccount")
    void aCustomerMayNotSendFromSomeoneElsesAccount(MockServer server) {
        assertThat(asCustomer(server).callerCanRead(WALLET)).isFalse();
    }

    @Test
    @PactTestFor(pactMethod = "missingAccount")
    void aCustomerMayNotSendFromAnAccountThatDoesNotExist(MockServer server) {
        assertThat(asCustomer(server).callerCanRead(WALLET)).isFalse();
    }

    // Postings: POST /internal/postings, as transfer-service (scope internal.postings)

    @Pact(consumer = "transfer-service")
    V4Pact debit(PactDslWithProvider builder) {
        return posting(builder, "the wallet holds enough money", "a debit from a wallet into MoMo clearing",
                "TRANSFER", WALLET, MOMO_CLEARING)
                .willRespondWith().status(201).body(posted(false))
                .toPact(V4Pact.class);
    }

    @Pact(consumer = "transfer-service")
    V4Pact debitAgain(PactDslWithProvider builder) {
        return posting(builder, "the debit was already posted", "the same debit sent again",
                "TRANSFER", WALLET, MOMO_CLEARING)
                .willRespondWith().status(200).body(posted(true))
                .toPact(V4Pact.class);
    }

    @Pact(consumer = "transfer-service")
    V4Pact reversal(PactDslWithProvider builder) {
        return posting(builder, "the debit was posted", "a reversal from MoMo clearing back to the wallet",
                "REVERSAL", MOMO_CLEARING, WALLET)
                .willRespondWith().status(201).body(posted(false))
                .toPact(V4Pact.class);
    }

    @Pact(consumer = "transfer-service")
    V4Pact insufficientFunds(PactDslWithProvider builder) {
        return refusal(builder, "the wallet holds too little money", "a debit larger than the balance",
                422, ErrorCode.INSUFFICIENT_FUNDS);
    }

    @Pact(consumer = "transfer-service")
    V4Pact unknownAccount(PactDslWithProvider builder) {
        return refusal(builder, "the credit account does not exist", "a debit into an account that does not exist",
                404, ErrorCode.ACCOUNT_NOT_FOUND);
    }

    @Pact(consumer = "transfer-service")
    V4Pact frozenWallet(PactDslWithProvider builder) {
        return refusal(builder, "the wallet is not active", "a debit from a frozen wallet",
                409, ErrorCode.ACCOUNT_NOT_ACTIVE);
    }

    @Pact(consumer = "transfer-service")
    V4Pact reusedTransferId(PactDslWithProvider builder) {
        return refusal(builder, "the transfer id was posted with other details", "a debit reusing a transfer id",
                422, ErrorCode.IDEMPOTENCY_KEY_REUSED);
    }

    @Test
    @PactTestFor(pactMethod = "debit")
    void aDebitIsPosted(MockServer server) {
        PostingResponse response = asService(server).post(PostingRequest.transfer(TRANSFER, WALLET, MOMO_CLEARING, AMOUNT));

        assertThat(response.transferId()).isEqualTo(TRANSFER);
        assertThat(response.postedAt()).isNotNull();
        assertThat(response.replayed()).isFalse();
    }

    @Test
    @PactTestFor(pactMethod = "debitAgain")
    void theSameDebitSentAgainIsAReplayNotASecondDebit(MockServer server) {
        PostingResponse response = asService(server).post(PostingRequest.transfer(TRANSFER, WALLET, MOMO_CLEARING, AMOUNT));

        assertThat(response.replayed()).isTrue();
    }

    @Test
    @PactTestFor(pactMethod = "reversal")
    void aReversalIsPosted(MockServer server) {
        PostingResponse response = asService(server).post(PostingRequest.reversal(TRANSFER, MOMO_CLEARING, WALLET, AMOUNT));

        assertThat(response.replayed()).isFalse();
    }

    @Test
    @PactTestFor(pactMethod = "insufficientFunds")
    void aDebitLargerThanTheBalanceIsRefused(MockServer server) {
        assertRefused(server, ErrorCode.INSUFFICIENT_FUNDS);
    }

    @Test
    @PactTestFor(pactMethod = "unknownAccount")
    void aDebitIntoAnUnknownAccountIsRefused(MockServer server) {
        assertRefused(server, ErrorCode.ACCOUNT_NOT_FOUND);
    }

    @Test
    @PactTestFor(pactMethod = "frozenWallet")
    void aDebitFromAFrozenWalletIsRefused(MockServer server) {
        assertRefused(server, ErrorCode.ACCOUNT_NOT_ACTIVE);
    }

    @Test
    @PactTestFor(pactMethod = "reusedTransferId")
    void aTransferIdReusedWithOtherDetailsIsRefused(MockServer server) {
        assertRefused(server, ErrorCode.IDEMPOTENCY_KEY_REUSED);
    }

    // The interactions

    private static V4Pact accountRead(PactDslWithProvider builder, String state, String description, int status) {
        return builder.given(state)
                .uponReceiving(description)
                .method("GET").path("/accounts/" + WALLET)
                .matchHeader("Authorization", BEARER, "Bearer " + CUSTOMER_TOKEN)
                .willRespondWith().status(status)
                .toPact(V4Pact.class);
    }

    private static au.com.dius.pact.consumer.dsl.PactDslRequestWithPath posting(PactDslWithProvider builder,
            String state, String description, String type, UUID debit, UUID credit) {
        return builder.given(state)
                .uponReceiving(description)
                .method("POST").path("/internal/postings")
                .matchHeader("Authorization", BEARER, "Bearer " + SERVICE_TOKEN)
                .matchHeader("Content-Type", "application/json.*", "application/json")
                .body(new PactDslJsonBody()
                        .uuid("transferId", TRANSFER)
                        .stringValue("postingType", type)
                        .uuid("debitAccountId", debit)
                        .uuid("creditAccountId", credit)
                        .decimalType("amount", AMOUNT));
    }

    private static V4Pact refusal(PactDslWithProvider builder, String state, String description, int status,
                                  ErrorCode code) {
        return posting(builder, state, description, "TRANSFER", WALLET, MOMO_CLEARING)
                .willRespondWith().status(status)
                .matchHeader("Content-Type", PROBLEM, "application/problem+json")
                .body(new PactDslJsonBody()
                        .stringValue("code", code.name())
                        .stringType("detail", "Explained for the client"))
                .toPact(V4Pact.class);
    }

    private static PactDslJsonBody posted(boolean replayed) {
        return new PactDslJsonBody()
                .uuid("transferId", TRANSFER)
                .stringMatcher("postedAt", TIMESTAMP, "2026-12-14T12:00:00.123456Z")
                .booleanValue("replayed", replayed);
    }

    // The client, as it runs in transfer-service

    private static AccountClient client(MockServer server) {
        ClientRegistration registration = ClientRegistration.withRegistrationId(ServiceTokenConfig.REGISTRATION)
                .clientId("transfer-service")
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri("http://auth-service/oauth2/token")
                .build();
        OAuth2AccessToken token = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, SERVICE_TOKEN,
                Instant.now(), Instant.now().plusSeconds(300));
        OAuth2AuthorizedClientManager tokens = mock(OAuth2AuthorizedClientManager.class);
        when(tokens.authorize(any())).thenReturn(new OAuth2AuthorizedClient(registration, "transfer-service", token));
        return new AccountClient(new AccountServiceProperties(URI.create(server.getUrl()), Duration.ofSeconds(2),
                Duration.ofSeconds(5)), RestClient.builder(), tokens, mock(OAuth2AuthorizedClientService.class));
    }

    private static AccountClient asService(MockServer server) {
        return client(server);
    }

    /** As a request from a signed-in customer: AccountClient relays their token. */
    private static AccountClient asCustomer(MockServer server) {
        Jwt jwt = Jwt.withTokenValue(CUSTOMER_TOKEN).header("alg", "RS256").subject(UUID.randomUUID().toString())
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        return client(server);
    }

    private static void assertRefused(MockServer server, ErrorCode code) {
        assertThatExceptionOfType(PostingRejectedException.class)
                .isThrownBy(() -> asService(server).post(PostingRequest.transfer(TRANSFER, WALLET, MOMO_CLEARING, AMOUNT)))
                .satisfies(e -> assertThat(e.code()).isEqualTo(code));
    }
}
