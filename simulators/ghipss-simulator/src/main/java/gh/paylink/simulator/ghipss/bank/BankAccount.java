package gh.paylink.simulator.ghipss.bank;

/** An account at one of the simulated banks. */
public record BankAccount(String bankCode, String bankName, String number, String holderName, String status) {

    public boolean active() {
        return "ACTIVE".equals(status);
    }
}
