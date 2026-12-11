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
                    "paylink.auth.refresh-token-ttl=8h",
                    "paylink.auth.web-client.client-id=paylink-web",
                    "paylink.auth.web-client.redirect-uris=http://localhost:5173/callback",
                    "paylink.auth.web-client.allowed-origin=http://localhost:5173",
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
    void refusesAWebClientWithoutRedirectUris() {
        runner.withPropertyValues(
                        "paylink.auth.clients.transfer-service.secret=" + "x".repeat(32),
                        "paylink.auth.web-client.redirect-uris=")
                .run(context -> assertThat(context).getFailure().rootCause()
                        .hasMessageContaining("webClient.redirectUris"));
    }

    @Test
    void aPartnerWithoutASecretIsAllowedAndLeftOut() {
        runner.withPropertyValues(
                        "paylink.auth.clients.transfer-service.secret=" + "x".repeat(32),
                        "paylink.auth.partners.demo-partner.secret=",
                        "paylink.auth.partners.demo-partner.scopes=accounts.lookup")
                .run(context -> assertThat(context.getBean(AuthProperties.class).partners().get("demo-partner").enabled())
                        .isFalse());
    }

    @Test
    void refusesAPartnerWithAnInternalScope() {
        runner.withPropertyValues(
                        "paylink.auth.clients.transfer-service.secret=" + "x".repeat(32),
                        "paylink.auth.partners.acme.secret=" + "p".repeat(32),
                        "paylink.auth.partners.acme.scopes=accounts.lookup,internal.postings")
                .run(context -> assertThat(context).getFailure().rootCause()
                        .hasMessageContaining("Partner acme asks for scopes [internal.postings]"));
    }

    @Test
    void refusesAShortPartnerSecret() {
        runner.withPropertyValues(
                        "paylink.auth.clients.transfer-service.secret=" + "x".repeat(32),
                        "paylink.auth.partners.acme.secret=short",
                        "paylink.auth.partners.acme.scopes=accounts.lookup")
                .run(context -> assertThat(context).getFailure().rootCause()
                        .hasMessageContaining("partners[acme].secret"));
    }

    @Test
    void refusesAShortClientSecret() {
        runner.withPropertyValues("paylink.auth.clients.transfer-service.secret=short")
                .run(context -> assertThat(context).getFailure().rootCause()
                        .hasMessageContaining("at least 32 characters"));
    }
}
