package gh.paylink.notification.message;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PhoneNumbersTest {

    @Test
    void keepsTheCountryCodeAndTheLastFourDigits() {
        assertThat(PhoneNumbers.mask("+233241234567")).isEqualTo("+233*****4567");
        assertThat(PhoneNumbers.mask("0241234567")).isEqualTo("******4567");
    }

    @Test
    void shortOrMissingNumbersShowNothing() {
        assertThat(PhoneNumbers.mask("+2331234")).isEqualTo("********");
        assertThat(PhoneNumbers.mask(null)).isEqualTo("<none>");
        assertThat(PhoneNumbers.mask(" ")).isEqualTo("<none>");
    }
}
