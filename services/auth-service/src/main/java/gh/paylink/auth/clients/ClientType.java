package gh.paylink.auth.clients;

/** What a Client Credentials client is, kept in its client settings. */
public enum ClientType {
    /** A PayLink service calling another (ADR 003). */
    SERVICE,
    /** An outside partner (#31): its tokens carry {@code roles: [PARTNER]}. */
    PARTNER;

    /** The client setting that holds the type. */
    public static final String SETTING = "paylink.client-type";
}
