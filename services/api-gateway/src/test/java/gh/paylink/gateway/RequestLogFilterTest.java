package gh.paylink.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RequestLogFilterTest {

    @Test
    void lineBreaksAndOtherControlCharactersCannotForgeALogLine() {
        assertThat(RequestLogFilter.forLog("/api/v1/transfers\r\nINFO forged line\tend\u0000"))
                .isEqualTo("/api/v1/transfers__INFO forged line_end_");
    }

    @Test
    void anythingButPrintableAsciiBecomesAnUnderscore() {
        assertThat(RequestLogFilter.forLog("/api/v1/caf\u00e9\u2028x")).isEqualTo("/api/v1/caf__x");
    }

    @Test
    void anOrdinaryPathIsLoggedAsItIs() {
        assertThat(RequestLogFilter.forLog("/api/v1/transfers/3f2a9c1e?accountId=a%0Ab"))
                .isEqualTo("/api/v1/transfers/3f2a9c1e?accountId=a%0Ab");
        assertThat(RequestLogFilter.forLog(null)).isNull();
    }
}
