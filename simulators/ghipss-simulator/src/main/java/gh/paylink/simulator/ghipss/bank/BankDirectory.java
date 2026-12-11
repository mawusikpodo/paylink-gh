package gh.paylink.simulator.ghipss.bank;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class BankDirectory {

    private final JdbcClient jdbc;

    public BankDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<BankAccount> find(String bankCode, String number) {
        return jdbc.sql("""
                        SELECT a.bank_code, b.name, a.number, a.holder_name, a.status
                        FROM bank_account a JOIN bank b ON b.code = a.bank_code
                        WHERE a.bank_code = ? AND a.number = ?""")
                .params(bankCode, number)
                .query((rs, row) -> new BankAccount(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)))
                .optional();
    }
}
