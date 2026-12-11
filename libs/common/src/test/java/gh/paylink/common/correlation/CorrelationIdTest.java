package gh.paylink.common.correlation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class CorrelationIdTest {

    @ParameterizedTest
    @ValueSource(strings = {"3f1c2a9e-7b4d-4e8a-9c21-7d4e5f6a8b90", "abc", "A-1"})
    void keepsSafeValues(String value) {
        assertThat(CorrelationId.isAcceptable(value)).isTrue();
        assertThat(CorrelationId.acceptOrCreate(value)).isEqualTo(value);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"has space", "line\nbreak", "quote\"", "{\"json\":1}", "ünïcode", "under_score"})
    void replacesUnsafeOrMissingValuesWithAUuid(String value) {
        assertThat(CorrelationId.isAcceptable(value)).isFalse();
        String id = CorrelationId.acceptOrCreate(value);
        assertThat(UUID.fromString(id)).isNotNull();
    }

    @Test
    void acceptsAtMost64Characters() {
        assertThat(CorrelationId.isAcceptable("a".repeat(64))).isTrue();
        assertThat(CorrelationId.isAcceptable("a".repeat(65))).isFalse();
    }
}
