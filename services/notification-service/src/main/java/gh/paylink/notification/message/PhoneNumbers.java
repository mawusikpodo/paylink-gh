package gh.paylink.notification.message;

import org.jspecify.annotations.Nullable;

/** Phone numbers as they may appear in logs and in notification_db: {@code +233*****4567}. */
public final class PhoneNumbers {

    private static final int KEEP_END = 4;

    private PhoneNumbers() {
    }

    /** Keeps the country code (+233) and the last 4 digits; everything between becomes {@code *}. */
    public static String mask(@Nullable String phoneNumber) {
        if (phoneNumber == null || phoneNumber.isBlank()) {
            return "<none>";
        }
        int keepStart = phoneNumber.startsWith("+") ? 4 : 0;
        if (phoneNumber.length() <= keepStart + KEEP_END) {
            return "*".repeat(phoneNumber.length());
        }
        int end = phoneNumber.length() - KEEP_END;
        return phoneNumber.substring(0, keepStart) + "*".repeat(end - keepStart) + phoneNumber.substring(end);
    }
}
