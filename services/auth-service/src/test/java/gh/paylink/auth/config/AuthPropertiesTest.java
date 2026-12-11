package gh.paylink.auth.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

class AuthPropertiesTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AuthProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withUserConfiguration(Config.class)
            .withPropertyValues(
                    "paylink.auth.signing-key=key.pem",
                    "paylink.auth.access-token-ttl=15m",
                    "paylink.auth.clients.transfer-service.scopes=internal.postings");

    @Test
    void startsWithALongEnoughSecret() {
        runner.withPropertyValues("paylink.auth.clients.transfer-service.secret=" + "x".repeat(32))
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void acceptsARelativeKeyPathAsTheLocalDefaultUses() {
        runner.withPropertyValues(
                        "paylink.auth.signing-key=../../deploy/secrets/auth-signing-key.pem",
                        "paylink.auth.clients.transfer-service.secret=" + "x".repeat(32))
                .run(context -> assertThat(context.getBean(AuthProperties.class).signingKeyPath())
                        .isEqualTo(java.nio.file.Path.of("../../deploy/secrets/auth-signing-key.pem")));
    }

    @Test
    void refusesToStartWithoutAClientSecret() {
        runner.run(context -> assertThat(context).getFailure().rootCause()
                .hasMessageContaining("clients[transfer-service].secret")
                .hasMessageContaining("dev-secrets.sh"));
    }

    @Test
    void refusesAShortClientSecret() {
        runner.withPropertyValues("paylink.auth.clients.transfer-service.secret=short")
                .run(context -> assertThat(context).getFailure().rootCause()
                        .hasMessageContaining("at least 32 characters"));
    }
}
