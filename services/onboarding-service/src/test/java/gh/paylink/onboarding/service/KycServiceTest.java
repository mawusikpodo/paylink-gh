package gh.paylink.onboarding.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class KycServiceTest {

    @Test
    void imagesAreRecognisedByTheirFirstBytes() {
        assertThat(KycService.imageType(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0})).isEqualTo("jpg");
        assertThat(KycService.imageType(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0})).isEqualTo("png");
        assertThat(KycService.imageType("GIF89a".getBytes())).isNull();
        assertThat(KycService.imageType("<svg/>".getBytes())).isNull();
        assertThat(KycService.imageType(new byte[0])).isNull();
    }
}
