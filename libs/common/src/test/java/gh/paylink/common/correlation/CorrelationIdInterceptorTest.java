package gh.paylink.common.correlation;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class CorrelationIdInterceptorTest {

    private final RestClient.Builder builder = RestClient.builder()
            .baseUrl("http://other-service")
            .requestInterceptor(new CorrelationIdInterceptor());
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final RestClient client = builder.build();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void passesTheCurrentIdOn() {
        MDC.put(CorrelationId.MDC_KEY, "abc-123");
        server.expect(requestTo("http://other-service/things"))
                .andExpect(header(CorrelationId.HEADER, "abc-123"))
                .andRespond(withSuccess());

        client.get().uri("/things").retrieve().toBodilessEntity();

        server.verify();
    }

    @Test
    void sendsNoHeaderOutsideARequest() {
        server.expect(requestTo("http://other-service/things"))
                .andExpect(headerDoesNotExist(CorrelationId.HEADER))
                .andRespond(withSuccess());

        client.get().uri("/things").retrieve().toBodilessEntity();

        server.verify();
    }

    /** The gateway's proxy copies the client's raw header; the checked ID in MDC must replace it. */
    @Test
    void theRequestsIdReplacesAnyCopiedHeader() {
        MDC.put(CorrelationId.MDC_KEY, "from-mdc");
        server.expect(requestTo("http://other-service/things"))
                .andExpect(header(CorrelationId.HEADER, "from-mdc"))
                .andRespond(withSuccess());

        client.get().uri("/things").header(CorrelationId.HEADER, "not safe {\"x\":1}").retrieve().toBodilessEntity();

        server.verify();
    }

    @Test
    void outsideARequestAnExplicitIdIsKept() {
        server.expect(requestTo("http://other-service/things"))
                .andExpect(header(CorrelationId.HEADER, "explicit"))
                .andRespond(withSuccess());

        client.get().uri("/things").header(CorrelationId.HEADER, "explicit").retrieve().toBodilessEntity();

        server.verify();
    }
}
