package gh.paylink.notification.sms;

import gh.paylink.notification.message.PhoneNumbers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** No provider: the message goes to the log, its number masked. notification_db keeps what was sent. */
@Component
public class SimulatedSmsSender implements SmsSender {

    private static final Logger log = LoggerFactory.getLogger(SimulatedSmsSender.class);

    @Override
    public void send(String phoneNumber, String text, String idempotencyKey) {
        log.info("SMS {} to {}: {}", idempotencyKey, PhoneNumbers.mask(phoneNumber), text);
    }
}
