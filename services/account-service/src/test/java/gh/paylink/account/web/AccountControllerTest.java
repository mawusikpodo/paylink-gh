package gh.paylink.account.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import gh.paylink.account.domain.Account;
import gh.paylink.account.domain.Customer;
import gh.paylink.account.domain.Direction;
import gh.paylink.account.domain.LedgerEntry;
import gh.paylink.account.domain.PostingType;
import gh.paylink.account.service.AccountService;
import gh.paylink.account.service.AccountService.AccountView;
import gh.paylink.account.TestSecurityConfiguration;
import gh.paylink.account.service.PostingService;
import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Web slice: request mapping, validation and error rendering, with the service layer mocked. */
@WebMvcTest(AccountController.class)
@Import({SecurityConfig.class, TestSecurityConfiguration.class})
class AccountControllerTest {

    private static final String ADMIN = "Bearer " + TestSecurityConfiguration.TOKENS.admin(UUID.randomUUID());

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private AccountService accounts;

    // Not used by AccountController, but its advice and siblings must not need a database.
    @MockitoBean
    private PostingService postings;

    @MockitoBean
    private AccountAccess accountAccess;

    private final Customer ama = new Customer("Ama Mensah", "+233241234567", UUID.randomUUID());
    private final Account wallet = Account.openWallet(ama.getId());

    @Test
    void openReturns201WithLocationAndBody() {
        given(accounts.openWallet("Ama Mensah", "+233241234567", ama.getAuthUserId()))
                .willReturn(new AccountView(wallet, Optional.of(ama)));

        assertThat(mvc.post().uri("/accounts").header("Authorization", ADMIN).contentType(MediaType.APPLICATION_JSON)
                .content(openRequest()))
                .hasStatus(201)
                .hasHeader("Location", "/accounts/" + wallet.getId())
                .bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("ACTIVE"))
                .hasPathSatisfying("$.currency", v -> v.assertThat().isEqualTo("GHS"))
                .hasPathSatisfying("$.customer.fullName", v -> v.assertThat().isEqualTo("Ama Mensah"));
    }

    @Test
    void invalidBodyIs400AndNeverReachesTheService() {
        assertThat(mvc.post().uri("/accounts").header("Authorization", ADMIN).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\": \"\", \"phoneNumber\": \"0241234567\"}"))
                .hasStatus(400)
                .bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("VALIDATION_FAILED"))
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray()
                        .containsExactly("authUserId", "fullName", "phoneNumber"));
        verifyNoInteractions(accounts);
    }

    @Test
    void duplicatePhoneIs409() {
        given(accounts.openWallet(any(), any(), any())).willThrow(new PayLinkException(ErrorCode.CUSTOMER_ALREADY_EXISTS));

        assertThat(mvc.post().uri("/accounts").header("Authorization", ADMIN).contentType(MediaType.APPLICATION_JSON)
                .content(openRequest()))
                .hasStatus(409)
                .bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("CUSTOMER_ALREADY_EXISTS"));
    }

    @Test
    void unknownAccountIs404() {
        UUID id = UUID.randomUUID();
        given(accounts.get(id)).willThrow(new PayLinkException(ErrorCode.ACCOUNT_NOT_FOUND, "Account " + id + " does not exist"));

        assertThat(mvc.get().uri("/accounts/{id}", id).header("Authorization", ADMIN))
                .hasStatus(404)
                .bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void malformedIdIs400() {
        assertThat(mvc.get().uri("/accounts/not-a-uuid").header("Authorization", ADMIN))
                .hasStatus(400)
                .bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("VALIDATION_FAILED"));
    }

    @Test
    void balanceShowsTwoDecimalGhs() {
        wallet.credit(new BigDecimal("12.50"));
        given(accounts.balance(wallet.getId())).willReturn(wallet);

        assertThat(mvc.get().uri("/accounts/{id}/balance", wallet.getId()).header("Authorization", ADMIN))
                .hasStatusOk()
                .bodyJson()
                .hasPathSatisfying("$.currency", v -> v.assertThat().isEqualTo("GHS"))
                .hasPathSatisfying("$.availableBalance", v -> v.assertThat().asNumber().isEqualTo(12.5));
    }

    @Test
    void entriesPassPagingThrough() {
        LedgerEntry entry = new LedgerEntry(wallet.getId(), UUID.randomUUID(), PostingType.TRANSFER,
                Direction.CREDIT, new BigDecimal("12.50"), new BigDecimal("12.50"), Instant.now());
        // The database assigns ids; this entry was never saved.
        ReflectionTestUtils.setField(entry, "id", 7L);
        given(accounts.entries(wallet.getId(), 2, 5))
                .willReturn(new PageImpl<>(List.of(entry), PageRequest.of(2, 5), 11));

        assertThat(mvc.get().uri("/accounts/{id}/entries?page=2&size=5", wallet.getId()).header("Authorization", ADMIN))
                .hasStatusOk()
                .bodyJson()
                .hasPathSatisfying("$.page", v -> v.assertThat().asNumber().isEqualTo(2))
                .hasPathSatisfying("$.totalElements", v -> v.assertThat().asNumber().isEqualTo(11))
                .hasPathSatisfying("$.content[0].id", v -> v.assertThat().asNumber().isEqualTo(7))
                .hasPathSatisfying("$.content[0].direction", v -> v.assertThat().isEqualTo("CREDIT"));
    }

    @Test
    void pageSizeOver100Is400() {
        assertThat(mvc.get().uri("/accounts/{id}/entries?size=101", wallet.getId()).header("Authorization", ADMIN))
                .hasStatus(400)
                .bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("VALIDATION_FAILED"));
        verifyNoInteractions(accounts);
    }

    private String openRequest() {
        return """
                {"fullName": "Ama Mensah", "phoneNumber": "+233241234567", "authUserId": "%s"}"""
                .formatted(ama.getAuthUserId());
    }
}
