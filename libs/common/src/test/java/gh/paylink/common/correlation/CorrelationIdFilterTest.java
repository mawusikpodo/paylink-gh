package gh.paylink.common.correlation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ServletException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class CorrelationIdFilterTest {

    private final CorrelationIdFilter filter = new CorrelationIdFilter();
    private final AtomicReference<String> seenInChain = new AtomicReference<>();
    private final MockFilterChain recordingChain =
            new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
                @Override
                protected void service(jakarta.servlet.http.HttpServletRequest req,
                                       jakarta.servlet.http.HttpServletResponse res) {
                    seenInChain.set(MDC.get(CorrelationId.MDC_KEY));
                }
            });

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void keepsTheCallersIdInMdcAndOnTheResponse() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(CorrelationId.HEADER, "abc-123");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, recordingChain);

        assertThat(seenInChain.get()).isEqualTo("abc-123");
        assertThat(response.getHeader(CorrelationId.HEADER)).isEqualTo("abc-123");
    }

    @Test
    void createsAUuidWhenTheRequestHasNone() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(new MockHttpServletRequest(), response, recordingChain);

        String id = response.getHeader(CorrelationId.HEADER);
        assertThat(UUID.fromString(id)).isNotNull();
        assertThat(seenInChain.get()).isEqualTo(id);
    }

    @Test
    void replacesAnUnsafeId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(CorrelationId.HEADER, "evil\n{\"level\":\"ERROR\"}");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, recordingChain);

        assertThat(UUID.fromString(response.getHeader(CorrelationId.HEADER))).isNotNull();
    }

    @Test
    void clearsMdcAfterTheRequest() throws Exception {
        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), recordingChain);

        assertThat(MDC.get(CorrelationId.MDC_KEY)).isNull();
    }

    @Test
    void clearsMdcWhenTheRequestFails() {
        MockFilterChain failing = new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res)
                    throws ServletException {
                throw new ServletException("boom");
            }
        };

        assertThatThrownBy(() -> filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), failing))
                .isInstanceOf(ServletException.class);
        assertThat(MDC.get(CorrelationId.MDC_KEY)).isNull();
    }

    @Test
    void aSecondDispatchOfTheSameRequestKeepsTheFirstId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse first = new MockHttpServletResponse();
        filter.doFilter(request, first, new MockFilterChain());

        // An error dispatch runs the filter again on the same request object.
        request.removeAttribute(CorrelationIdFilter.class.getName() + ".FILTERED");
        MockHttpServletResponse second = new MockHttpServletResponse();
        filter.doFilter(request, second, new MockFilterChain());

        assertThat(second.getHeader(CorrelationId.HEADER)).isEqualTo(first.getHeader(CorrelationId.HEADER));
    }
}
