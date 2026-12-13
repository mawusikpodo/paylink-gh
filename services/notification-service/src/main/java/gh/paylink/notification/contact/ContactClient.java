package gh.paylink.notification.contact;

import gh.paylink.common.security.ServiceTokens;
import gh.paylink.notification.NotificationProperties;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** A wallet holder's phone number from account-service ({@code GET /internal/accounts/{id}/contact}, scope accounts.contact). */
@Component
public class ContactClient {

    /** The registration under {@code spring.security.oauth2.client.registration}. */
    public static final String REGISTRATION = "account-service";

    private static final Logger log = LoggerFactory.getLogger(ContactClient.class);

    record Contact(UUID accountId, String phoneNumber) {
    }

    private final RestClient rest;

    public ContactClient(NotificationProperties properties, RestClient.Builder builder,
                         OAuth2AuthorizedClientManager serviceTokenManager, OAuth2AuthorizedClientService serviceTokens) {
        this.rest = builder.clone()
                .baseUrl(properties.accountService().url().toString())
                .requestInterceptor(ServiceTokens.interceptor(serviceTokenManager, serviceTokens,
                        REGISTRATION, "notification-service"))
                .build();
    }

    /**
     * @throws NoContactException          for an unknown account or one with no customer (404)
     * @throws ContactUnavailableException for no clear answer
     */
    public String phoneNumber(UUID accountId) {
        try {
            return rest.get().uri("/internal/accounts/{id}/contact", accountId)
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        if (status == 200) {
                            Contact contact = response.bodyTo(Contact.class);
                            if (contact == null || contact.phoneNumber() == null) {
                                throw new ContactUnavailableException("account-service sent no phone number for " + accountId);
                            }
                            return contact.phoneNumber();
                        }
                        if (status == 404) {
                            throw new NoContactException(accountId);
                        }
                        throw new ContactUnavailableException("account-service answered " + status + " for " + accountId);
                    });
        } catch (OAuth2AuthorizationException | RestClientException e) {
            // The exception's class and message only: no response body, so no customer data.
            log.debug("account-service unreachable for {}", accountId, e);
            throw new ContactUnavailableException("Could not reach account-service for " + accountId + ": " + e);
        }
    }
}
