package gh.paylink.common.correlation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;

class CorrelationIdAutoConfigurationTest {

    private final AutoConfigurations config = AutoConfigurations.of(CorrelationIdAutoConfiguration.class);

    @Test
    void servletAppsGetTheFilterFirstInTheChainAndTheRestClientCustomizer() {
        new WebApplicationContextRunner().withConfiguration(config).run(context -> {
            FilterRegistrationBean<?> registration = context.getBean(FilterRegistrationBean.class);
            assertThat(registration.getFilter()).isInstanceOf(CorrelationIdFilter.class);
            assertThat(registration.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
            assertThat(context).hasSingleBean(RestClientCustomizer.class);
        });
    }

    @Test
    void nonWebAppsGetNoFilter() {
        new ApplicationContextRunner().withConfiguration(config).run(context ->
                assertThat(context).doesNotHaveBean(FilterRegistrationBean.class));
    }
}
