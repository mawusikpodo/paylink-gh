package gh.paylink.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import gh.paylink.common.security.TestTokens;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.config.RouteProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * #29: every public route is under /api/v1, and a deprecated route carries the Deprecation, Sunset
 * and Link headers from route config alone (docs/api/deprecation-policy.md). The example route is
 * added through {@code routes-map}, so the real {@code routes} list stays as configured.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "REDIS_URL=redis://127.0.0.1:9",
        VersioningIT.DEPRECATED + "predicates[0]=Path=/api/v1/legacy/**",
        VersioningIT.DEPRECATED + "filters[0]=StripPrefix=2",
        VersioningIT.DEPRECATED + "filters[1]=Deprecated=2027-01-01, 2027-08-01"})
@Import(VersioningIT.Tokens.class)
class VersioningIT {

    static final String DEPRECATED = "spring.cloud.gateway.server.webmvc.routes-map.deprecated-example.";

    static final TestTokens TOKENS = TestTokens.generate();

    /** Stands in for a service: answers 200 "ok" to anything. */
    static final HttpServer UPSTREAM = startUpstream();

    @TestConfiguration(proxyBeanMethods = false)
    static class Tokens {
        @Bean
        JwtDecoder jwtDecoder() {
            return TOKENS.decoder();
        }
    }

    @DynamicPropertySource
    static void upstream(DynamicPropertyRegistry registry) {
        String url = "http://127.0.0.1:" + UPSTREAM.getAddress().getPort();
        registry.add("spring.cloud.gateway.server.webmvc.routes-map.deprecated-example.uri", () -> url);
        registry.add("ACCOUNT_SERVICE_URL", () -> url);
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
    }

    @Autowired
    private GatewayMvcProperties gateway;

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void everyConfiguredRouteIsUnderApiV1() {
        List<RouteProperties> routes = Stream.concat(gateway.getRoutes().stream(), gateway.getRoutesMap().values().stream())
                .toList();
        assertThat(routes).extracting(RouteProperties::getId)
                .contains("accounts-v1", "transfers-v1", "onboarding-v1");

        List<String> paths = routes.stream()
                .flatMap(route -> route.getPredicates().stream())
                .filter(predicate -> "Path".equals(predicate.getName()))
                .flatMap(predicate -> predicate.getArgs().values().stream())
                .flatMap(value -> Stream.of(value.split(",")))
                .map(String::strip)
                .toList();
        assertThat(paths).isNotEmpty().allSatisfy(path -> assertThat(path).startsWith("/api/v1/"));
        assertThat(routes).allSatisfy(route -> assertThat(route.getPredicates())
                .as("route %s has a Path predicate", route.getId())
                .anyMatch(predicate -> "Path".equals(predicate.getName())));
    }

    @Test
    void unversionedAndUnknownVersionsAreNotRouted() throws Exception {
        String admin = TOKENS.admin(UUID.randomUUID());
        assertThat(get("/accounts/" + UUID.randomUUID(), admin).statusCode()).isEqualTo(404);
        assertThat(get("/api/v2/accounts/" + UUID.randomUUID(), admin).statusCode()).isEqualTo(404);
        assertThat(get("/api/v1/accounts/" + UUID.randomUUID(), admin).statusCode()).as("v1 is routed").isEqualTo(200);
    }

    @Test
    void aDeprecatedRouteCarriesDeprecationSunsetAndLink() throws Exception {
        HttpResponse<String> response = get("/api/v1/legacy/thing", TOKENS.customer(UUID.randomUUID()));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Deprecation")).contains("@1798761600"); // 2027-01-01T00:00Z
        assertThat(response.headers().firstValue("Sunset")).contains("Sun, 01 Aug 2027 00:00:00 GMT");
        assertThat(response.headers().allValues("Sunset")).as("one value, not split at its comma").hasSize(1);
        assertThat(response.headers().firstValue("Link"))
                .contains("<https://github.com/mawusikpodo/paylink-gh/blob/main/docs/api/changelog.md>; rel=\"deprecation\"");
    }

    @Test
    void currentRoutesAreNotDeprecated() throws Exception {
        HttpResponse<String> response = get("/api/v1/accounts/" + UUID.randomUUID(), TOKENS.admin(UUID.randomUUID()));

        assertThat(response.headers().firstValue("Deprecation")).isEmpty();
        assertThat(response.headers().firstValue("Sunset")).isEmpty();
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpServer startUpstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
