package gh.paylink.account.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

import au.com.dius.pact.provider.junit5.PactVerificationContext;
import au.com.dius.pact.provider.junitsupport.Provider;
import au.com.dius.pact.provider.junitsupport.State;
import au.com.dius.pact.provider.junitsupport.loader.PactFolder;
import au.com.dius.pact.provider.spring.spring7.PactVerificationSpring7Provider;
import au.com.dius.pact.provider.spring.spring7.Spring7MockMvcTestTarget;
import gh.paylink.account.TestSecurityConfiguration;
import gh.paylink.account.domain.Account;
import gh.paylink.account.domain.Customer;
import gh.paylink.account.domain.PostingType;
import gh.paylink.account.service.AccountService;
import gh.paylink.account.service.AccountService.AccountView;
import gh.paylink.account.service.PostingCommand;
import gh.paylink.account.service.PostingResult;
import gh.paylink.account.service.PostingService;
import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * #80: account-service keeps its contract with transfer-service. Every interaction in
 * {@code src/test/resources/pacts/}, written by transfer-service's AccountServicePactTest, is
 * replayed against the real controllers, validation, security rules and error rendering; the
 * services behind them are mocked, because this checks the API's shape, not the ledger (the ITs do).
 *
 * <p>A renamed or dropped field, another status or another error code fails this build and names
 * the interaction. Each {@code @State} sets up its provider state by the name the consumer gave it.
 */
@WebMvcTest({AccountController.class, PostingController.class})
@Import({SecurityConfig.class, TestSecurityConfiguration.class})
@Provider("account-service")
@PactFolder("pacts")
class TransferServiceContractTest {

    /** What transfer-service sends: its own Client Credentials token for postings. */
    private static final String SERVICE = TestSecurityConfiguration.TOKENS.service("transfer-service",
            "internal.postings");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AccountService accounts;

    @MockitoBean
    private PostingService postings;

    // By the name the owner rule's SpEL refers to (@accountAccess).
    @MockitoBean(name = "accountAccess")
    private AccountAccess accountAccess;

    private final UUID customer = UUID.randomUUID();

    @BeforeEach
    void target(PactVerificationContext context) {
        context.setTarget(new Spring7MockMvcTestTarget(mockMvc, List.of(), List.of(), List.of(), false, ""));
    }

    @TestTemplate
    @ExtendWith(PactVerificationSpring7Provider.class)
    void keepsTheContract(PactVerificationContext context, MockHttpServletRequestBuilder request) {
        // The pact holds example tokens; send real signed ones, as the consumer would get them.
        request.with(r -> {
            String token = r.getRequestURI().startsWith("/internal/")
                    ? SERVICE : TestSecurityConfiguration.TOKENS.customer(customer);
            r.removeHeader(HttpHeaders.AUTHORIZATION);
            r.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            return r;
        });
        context.verifyInteraction();
    }

    // GET /accounts/{id}: the owner rule (AccountController.OWNER_OR_ADMIN)

    @State("the caller owns the account")
    void callerOwnsTheAccount() {
        given(accountAccess.isOwner(any(), any())).willReturn(true);
        Customer owner = new Customer("Ama Mensah", "+233241234567", customer);
        given(accounts.get(any())).willReturn(new AccountView(Account.openWallet(owner.getId()), Optional.of(owner)));
    }

    @State({"the account belongs to another customer", "the account does not exist"})
    void callerDoesNotOwnTheAccount() {
        given(accountAccess.isOwner(any(), any())).willReturn(false);
    }

    // POST /internal/postings

    @State({"the wallet holds enough money", "the debit was posted"})
    void postingApplies() {
        given(postings.post(any())).willAnswer(call -> result(call.getArgument(0), false));
    }

    @State("the debit was already posted")
    void postingReplays() {
        given(postings.post(any())).willAnswer(call -> result(call.getArgument(0), true));
    }

    @State("the wallet holds too little money")
    void insufficientFunds() {
        refuse(ErrorCode.INSUFFICIENT_FUNDS);
    }

    @State("the credit account does not exist")
    void creditAccountMissing() {
        refuse(ErrorCode.ACCOUNT_NOT_FOUND);
    }

    @State("the wallet is not active")
    void walletFrozen() {
        refuse(ErrorCode.ACCOUNT_NOT_ACTIVE);
    }

    @State("the transfer id was posted with other details")
    void transferIdReused() {
        refuse(ErrorCode.IDEMPOTENCY_KEY_REUSED);
    }

    private void refuse(ErrorCode code) {
        given(postings.post(any())).willThrow(new PayLinkException(code, code.title()));
    }

    private static PostingResult result(PostingCommand command, boolean replayed) {
        return new PostingResult(command.transferId(),
                command.postingType() == null ? PostingType.TRANSFER : command.postingType(),
                command.debitAccountId(), command.creditAccountId(), command.amount(),
                Instant.parse("2026-12-14T12:00:00.123456Z"), replayed);
    }
}
