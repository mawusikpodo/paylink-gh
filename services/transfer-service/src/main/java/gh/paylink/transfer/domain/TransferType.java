package gh.paylink.transfer.domain;

/** Where the money goes. Only WALLET is accepted until the rails arrive in Phase 3. */
public enum TransferType {
    WALLET, BANK, MOMO
}
