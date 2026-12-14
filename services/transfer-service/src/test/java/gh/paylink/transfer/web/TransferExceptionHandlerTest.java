package gh.paylink.transfer.web;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.common.ErrorCode;
import gh.paylink.transfer.client.AccountServiceUnavailableException;
import gh.paylink.transfer.idempotency.KeyInProgressException;
import gh.paylink.transfer.service.TransferOutcomeUnknownException;
import java.net.URI;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/**
 * What a client is told when transfer-service cannot finish a request (#78). The two 503s differ
 * on purpose: one means nothing happened and a retry is safe, the other means a transfer exists
 * and must be checked before anything is sent again.
 */
class TransferExceptionHandlerTest {

    private final TransferExceptionHandler handler = new TransferExceptionHandler();

    @Test
    void anAccessCheckWithoutAnAnswerSaysNothingWasSent() {
        ResponseEntity<ProblemDetail> response = handler.accountServiceUnavailable(
                new AccountServiceUnavailableException("account-service did not answer", null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getLocation()).isNull();
        assertThat(response.getBody().getProperties()).containsEntry("code", ErrorCode.SERVICE_UNAVAILABLE.name())
                .doesNotContainKey(TransferController.TRANSFER_ID);
        assertThat(response.getBody().getDetail()).contains("nothing was sent");
    }

    @Test
    void anUnconfirmedDebitPointsTheClientAtTheTransferToCheck() {
        UUID transferId = UUID.randomUUID();

        ResponseEntity<ProblemDetail> response = handler.outcomeUnknown(new TransferOutcomeUnknownException(transferId,
                new AccountServiceUnavailableException("read timed out", null)));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getLocation()).isEqualTo(URI.create("/transfers/" + transferId));
        assertThat(response.getBody().getProperties()).containsEntry("code", ErrorCode.SERVICE_UNAVAILABLE.name())
                .containsEntry(TransferController.TRANSFER_ID, transferId);
        assertThat(response.getBody().getDetail()).contains(transferId.toString()).contains("before sending again");
    }

    @Test
    void aKeyStillInUseAsksForARetryAndNamesItsTransferOnlyWhenThereIsOne() {
        UUID transferId = UUID.randomUUID();

        ResponseEntity<ProblemDetail> known = handler.keyInProgress(new KeyInProgressException(transferId));
        ResponseEntity<ProblemDetail> unknown = handler.keyInProgress(new KeyInProgressException(null));

        assertThat(known.getStatusCode()).isEqualTo(unknown.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(known.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
        assertThat(known.getHeaders().getLocation()).isEqualTo(URI.create("/transfers/" + transferId));
        assertThat(unknown.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
        assertThat(unknown.getHeaders().getLocation()).isNull();
        assertThat(unknown.getBody().getProperties()).doesNotContainKey(TransferController.TRANSFER_ID);
    }
}
