package gh.paylink.simulator.ghipss.web;

import gh.paylink.simulator.ghipss.bank.BankAccount;

/** A name enquiry's answer: whose account it is, and whether it can receive money. */
public record AccountResponse(String bankCode, String bankName, String accountNumber, String accountName,
                              String status) {

    static AccountResponse of(BankAccount account) {
        return new AccountResponse(account.bankCode(), account.bankName(), account.number(), account.holderName(),
                account.status());
    }
}
