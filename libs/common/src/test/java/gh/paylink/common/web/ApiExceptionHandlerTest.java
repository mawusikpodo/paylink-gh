package gh.paylink.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

class ApiExceptionHandlerTest {

    private final MockMvcTester mvc = MockMvcTester.of(
            java.util.List.of(new TestController()),
            builder -> builder.setControllerAdvice(new ApiExceptionHandler()).build());

    @Test
    void businessErrorsCarryTheirCodeAndStatus() {
        assertThat(mvc.get().uri("/broke"))
                .hasStatus(422)
                .bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("INSUFFICIENT_FUNDS"))
                .hasPathSatisfying("$.detail", v -> v.assertThat().isEqualTo("Balance is 5.00 GHS"));
    }

    @Test
    void extraPropertiesAndRetryAfterReachTheClient() {
        assertThat(mvc.get().uri("/slow-down"))
                .hasStatus(429)
                .hasHeader("Retry-After", "2")
                .bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("RATE_LIMITED"))
                .hasPathSatisfying("$.attemptsLeft", v -> v.assertThat().asNumber().isEqualTo(3));
    }

    @Test
    void invalidBodiesListEveryFieldError() {
        assertThat(mvc.post().uri("/things").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\",\"amount\":-1}"))
                .hasStatus(400)
                .bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("VALIDATION_FAILED"))
                .hasPathSatisfying("$.errors[0].field", v -> v.assertThat().isEqualTo("amount"))
                .hasPathSatisfying("$.errors[1].field", v -> v.assertThat().isEqualTo("name"));
    }

    @Test
    void malformedPathValuesAreValidationErrors() {
        assertThat(mvc.get().uri("/things/not-a-uuid"))
                .hasStatus(400)
                .bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("VALIDATION_FAILED"));
    }

    @Test
    void unexpectedErrorsHideTheirMessage() {
        assertThat(mvc.get().uri("/crash"))
                .hasStatus(500)
                .bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("INTERNAL_ERROR"))
                .hasPathSatisfying("$.detail", v -> v.assertThat().asString().doesNotContain("secret"));
    }

    @Test
    void springStatusesMapToCodes() {
        assertThat(ApiExceptionHandler.codeFor(HttpStatusCode.valueOf(404))).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND);
        assertThat(ApiExceptionHandler.codeFor(HttpStatusCode.valueOf(415))).isEqualTo(ErrorCode.REQUEST_NOT_SUPPORTED);
        assertThat(ApiExceptionHandler.codeFor(HttpStatusCode.valueOf(502))).isEqualTo(ErrorCode.INTERNAL_ERROR);
    }

    record Thing(@NotBlank String name, @Positive BigDecimal amount) {
    }

    @RestController
    static class TestController {

        @GetMapping("/slow-down")
        void slowDown() {
            throw new PayLinkException(ErrorCode.RATE_LIMITED, "Wait a moment")
                    .withProperty("attemptsLeft", 3)
                    .retryAfter(java.time.Duration.ofMillis(1500));
        }

        @GetMapping("/broke")
        String broke() {
            throw new PayLinkException(ErrorCode.INSUFFICIENT_FUNDS, "Balance is 5.00 GHS");
        }

        @GetMapping("/crash")
        String crash() {
            throw new IllegalStateException("secret connection string");
        }

        @GetMapping("/things/{id}")
        String thing(@PathVariable UUID id) {
            return id.toString();
        }

        @PostMapping("/things")
        String create(@Valid @RequestBody Thing thing) {
            return thing.name();
        }
    }
}
