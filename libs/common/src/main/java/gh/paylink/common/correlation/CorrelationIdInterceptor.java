package gh.paylink.common.correlation;

import java.io.IOException;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Puts the current request's correlation ID on outgoing HTTP calls. Within a request it replaces
 * any value already there: the api-gateway's proxy copies the client's headers as sent, and only
 * the ID the filter checked may travel on. Calls made outside a request (a scheduled job) keep what
 * they set, or carry none and the service called creates its own.
 */
public class CorrelationIdInterceptor implements ClientHttpRequestInterceptor {

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        CorrelationId.current().ifPresent(id -> request.getHeaders().set(CorrelationId.HEADER, id));
        return execution.execute(request, body);
    }
}
