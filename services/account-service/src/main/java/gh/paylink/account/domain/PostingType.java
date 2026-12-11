package gh.paylink.account.domain;

/** Why a posting was made. A transfer has at most one of each, which is what makes postings idempotent. */
public enum PostingType {
    TRANSFER, REVERSAL
}
