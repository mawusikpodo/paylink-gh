package gh.paylink.account.domain;

/** Only ACTIVE accounts can be debited or credited. */
public enum AccountStatus {
    ACTIVE, FROZEN, CLOSED
}
