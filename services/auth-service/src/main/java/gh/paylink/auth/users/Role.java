package gh.paylink.auth.users;

/** What a user may do. Tokens carry these in the {@code roles} claim. */
public enum Role {
    CUSTOMER,
    ADMIN
}
