package gh.paylink.gateway.versioning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import org.junit.jupiter.api.Test;

class DeprecationFiltersTest {

    @Test
    void sunsetMustComeAfterDeprecation() {
        assertThatThrownBy(() -> DeprecationFilters.deprecated("2027-08-01", "2027-01-01"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be after");
        assertThatThrownBy(() -> DeprecationFilters.deprecated("2027-01-01", "2027-01-01"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sunsetIsAnImfFixdate() {
        assertThat(DeprecationFilters.HTTP_DATE.format(LocalDate.of(2027, 8, 1).atStartOfDay(ZoneOffset.UTC)))
                .isEqualTo("Sun, 01 Aug 2027 00:00:00 GMT");
    }

    @Test
    void datesMustBeIso() {
        assertThatThrownBy(() -> DeprecationFilters.deprecated("1 Jan 2027", "2027-08-01"))
                .isInstanceOf(DateTimeParseException.class);
    }
}
