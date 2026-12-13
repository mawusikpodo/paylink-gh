package gh.paylink.notification.kafka;

import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.stereotype.Component;

/**
 * The replay tool: {@code /admin/deadletters} on the management port, which listens on localhost only.
 * GET shows how many dead letters wait; POST handles them again ({@link DeadLetterReplay}).
 * See {@code docs/runbooks/notification-dead-letters.md}.
 */
@Component
@Endpoint(id = "deadletters")
public class DeadLettersEndpoint {

    public record Waiting(long waiting) {
    }

    private final DeadLetterReplay replay;

    public DeadLettersEndpoint(DeadLetterReplay replay) {
        this.replay = replay;
    }

    @ReadOperation
    public Waiting waiting() {
        return new Waiting(replay.waiting());
    }

    @WriteOperation
    public DeadLetterReplay.Result replay() {
        return replay.replay();
    }
}
