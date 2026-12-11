package gh.paylink.transfer;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Base for integration tests: transfer-service against real Postgres and a real account-service. */
@SpringBootTest(properties = {
        "server.address=127.0.0.1",
        // Short enough that the "account-service hangs" test runs quickly.
        "paylink.account-service.read-timeout=2s"})
public abstract class IntegrationTest {

    protected final AccountServiceApi accounts = new AccountServiceApi();

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", Containers.POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", Containers.POSTGRES::getUsername);
        registry.add("spring.datasource.password", Containers.POSTGRES::getPassword);
        registry.add("paylink.account-service.url", Containers::accountServiceUrl);
    }
}
