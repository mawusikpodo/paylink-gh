package gh.paylink.common.correlation;

import java.io.IOException;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Copies the current request's correlation ID onto outgoing HTTP calls. Calls made outside a
 * request (a scheduled job) carry none, and the service called creates its own.
 */
public class CorrelationIdInterceptor implements ClientHttpRequestInterceptor {

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        if (!request.getHeaders().containsHeader(CorrelationId.HEADER)) {
            CorrelationId.current().ifPresent(id -> request.getHeaders().set(CorrelationId.HEADER, id));
        }
        return execution.execute(request, body);
    }
}
