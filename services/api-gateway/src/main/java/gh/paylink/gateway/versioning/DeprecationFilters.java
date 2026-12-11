package gh.paylink.gateway.versioning;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.cloud.gateway.server.mvc.common.Shortcut;
import org.springframework.cloud.gateway.server.mvc.filter.SimpleFilterSupplier;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * The route filter {@code Deprecated=<deprecated on>, <sunset on>} (ISO dates, UTC) for
 * docs/api/deprecation-policy.md. It adds {@code Deprecation} (RFC 9745), {@code Sunset}
 * (RFC 8594) and a {@code Link} to the changelog. The gateway's {@code AddResponseHeader} cannot
 * carry a {@code Sunset}: it splits values on commas, and an HTTP date has one.
 */
public final class DeprecationFilters {

    public static final String CHANGELOG =
            "https://github.com/mawusikpodo/paylink-gh/blob/main/docs/api/changelog.md";

    /** IMF-fixdate (RFC 9110): two-digit day, which {@code RFC_1123_DATE_TIME} does not give. */
    static final DateTimeFormatter HTTP_DATE =
            DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.ENGLISH);

    private DeprecationFilters() {
    }

    /** Dates are checked when the route is built, so a wrong one stops the gateway at startup. */
    @Shortcut({"deprecatedOn", "sunsetOn"})
    public static HandlerFilterFunction<ServerResponse, ServerResponse> deprecated(String deprecatedOn, String sunsetOn) {
        LocalDate deprecated = LocalDate.parse(deprecatedOn.strip());
        LocalDate sunset = LocalDate.parse(sunsetOn.strip());
        if (!sunset.isAfter(deprecated)) {
            throw new IllegalArgumentException("Sunset " + sunset + " must be after deprecation " + deprecated);
        }
        String deprecation = "@" + deprecated.atStartOfDay(ZoneOffset.UTC).toEpochSecond();
        String sunsetDate = HTTP_DATE.format(sunset.atStartOfDay(ZoneOffset.UTC));
        String link = "<" + CHANGELOG + ">; rel=\"deprecation\"";
        return (request, next) -> {
            ServerResponse response = next.handle(request);
            response.headers().set("Deprecation", deprecation);
            response.headers().set("Sunset", sunsetDate);
            response.headers().add("Link", link);
            return response;
        };
    }

    /** Registered in META-INF/spring.factories, where the gateway looks for route filters. */
    public static class Supplier extends SimpleFilterSupplier {
        public Supplier() {
            super(DeprecationFilters.class);
        }
    }
}
