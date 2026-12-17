package gh.paylink.simulator.faults;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import gh.paylink.common.audit.AuditTrail;
import java.time.Duration;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.endpoint.InvalidEndpointRequestException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * {@code /admin/faults} (#78): how a chaos run sets and clears faults on a running simulator. A
 * change touches only the settings it names; a bad one is a 400 and leaves the faults as they were.
 */
class FaultsEndpointTest {

    private final FaultInjector injector = new FaultInjector(RandomGenerator.getDefault());
    private final FaultsEndpoint endpoint = new FaultsEndpoint(injector);

    /** #131: with an audit trail, each change is recorded; the actor is the port and the caller's address. */
    @Test
    void changesAreAuditedWithTheCallersAddress() {
        AuditTrail audit = mock(AuditTrail.class);
        FaultsEndpoint audited = new FaultsEndpoint(injector, audit);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.42.0.7");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            audited.change(0.2, null, null, null, null, null, null);
            verify(audit).succeeded(eq("management-port@10.42.0.7"), eq("FAULTS_CHANGE"), eq("faults"),
                    startsWith("now Faults[failureRate=0.2,"));

            assertThatExceptionOfType(InvalidEndpointRequestException.class)
                    .isThrownBy(() -> audited.change(null, 3.0, null, null, null, null, null));
            verify(audit).failed(eq("management-port@10.42.0.7"), eq("FAULTS_CHANGE"), eq("faults"),
                    any(IllegalArgumentException.class));

            audited.reset();
            verify(audit).succeeded(eq("management-port@10.42.0.7"), eq("FAULTS_RESET"), eq("faults"), anyString());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void outsideARequestTheAddressIsUnknown() {
        AuditTrail audit = mock(AuditTrail.class);
        new FaultsEndpoint(injector, audit).reset();
        verify(audit).succeeded(eq("management-port@unknown"), eq("FAULTS_RESET"), eq("faults"), anyString());
    }

    @Test
    void readingShowsTheFaultsInForce() {
        Faults faults = new Faults(0.1, 0.05, 0.2, Duration.ofSeconds(1), 0.3, 0.4, 0.5);
        injector.set(faults);

        assertThat(endpoint.faults()).isEqualTo(faults);
    }

    @Test
    void aChangeSetsOnlyTheSettingsItNames() {
        injector.set(new Faults(0.1, 0.05, 0.2, Duration.ofSeconds(1), 0.3, 0.4, 0.5));

        Faults after = endpoint.change(0.25, null, null, Duration.ofSeconds(3), null, null, 0.0);

        assertThat(after).isEqualTo(new Faults(0.25, 0.05, 0.2, Duration.ofSeconds(3), 0.3, 0.4, 0.0));
        assertThat(injector.current()).isEqualTo(after);
    }

    @Test
    void anImpossibleSettingIsRefusedAndTheFaultsStayAsTheyWere() {
        Faults before = new Faults(0.1, 0.05, 0, Duration.ZERO, 0, 0, 0);
        injector.set(before);

        assertThatExceptionOfType(InvalidEndpointRequestException.class)
                .isThrownBy(() -> endpoint.change(1.5, null, null, null, null, null, null))
                .withMessageContaining("failureRate");
        assertThatExceptionOfType(InvalidEndpointRequestException.class)
                .isThrownBy(() -> endpoint.change(null, 0.95, null, null, null, null, null))
                .withMessageContaining("together");
        assertThatExceptionOfType(InvalidEndpointRequestException.class)
                .isThrownBy(() -> endpoint.change(null, null, null, Duration.ofMinutes(2), null, null, null))
                .withMessageContaining("latency");
        assertThat(injector.current()).isEqualTo(before);
    }

    @Test
    void resettingTurnsEveryFaultOff() {
        injector.set(new Faults(0.1, 0.05, 0.2, Duration.ofSeconds(1), 0.3, 0.4, 0.5));

        assertThat(endpoint.reset()).isEqualTo(Faults.NONE);
        assertThat(injector.current()).isEqualTo(Faults.NONE);
    }
}
