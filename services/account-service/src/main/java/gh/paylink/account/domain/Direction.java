package gh.paylink.account.domain;

/** Which side of a posting an entry is on. A credit raises an account's balance; a debit lowers it. */
public enum Direction {
    DEBIT, CREDIT
}
