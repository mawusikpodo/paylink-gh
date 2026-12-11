package gh.paylink.account.domain;

/** What an account is for. Wallets belong to customers and never go negative; system accounts (funding, settlement) may. */
public enum AccountType {
    WALLET, SYSTEM
}
