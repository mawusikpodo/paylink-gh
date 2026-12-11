package gh.paylink.auth.users;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Plain JDBC, like the rest of auth-service's storage. */
@Repository
public class UserRepository {

    private static final String SELECT = """
            SELECT u.id, u.username, u.password_hash, u.enabled, array_agg(r.role) AS roles
            FROM users u JOIN user_role r ON r.user_id = u.id
            """;

    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UserAccount> findByUsername(String username) {
        return jdbc.sql(SELECT + " WHERE u.username = :username GROUP BY u.id")
                .param("username", username)
                .query(UserRepository::map)
                .optional();
    }

    public Optional<UserAccount> findById(UUID id) {
        return jdbc.sql(SELECT + " WHERE u.id = :id GROUP BY u.id")
                .param("id", id)
                .query(UserRepository::map)
                .optional();
    }

    /** Inserts the user and its roles. A taken username throws {@code DuplicateKeyException}. */
    public UserAccount insert(String username, String passwordHash, Set<Role> roles) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO users (id, username, password_hash) VALUES (:id, :username, :hash)")
                .param("id", id).param("username", username).param("hash", passwordHash)
                .update();
        for (Role role : roles) {
            jdbc.sql("INSERT INTO user_role (user_id, role) VALUES (:id, :role)")
                    .param("id", id).param("role", role.name())
                    .update();
        }
        return new UserAccount(id, username, passwordHash, true, roles);
    }

    public void setEnabled(UUID id, boolean enabled) {
        jdbc.sql("UPDATE users SET enabled = :enabled WHERE id = :id")
                .param("enabled", enabled).param("id", id)
                .update();
    }

    private static UserAccount map(ResultSet rs, int row) throws SQLException {
        Array roles = rs.getArray("roles");
        Set<Role> parsed = Arrays.stream((Object[]) roles.getArray())
                .map(role -> Role.valueOf((String) role))
                .collect(Collectors.toUnmodifiableSet());
        return new UserAccount(rs.getObject("id", UUID.class), rs.getString("username"),
                rs.getString("password_hash"), rs.getBoolean("enabled"), parsed);
    }
}
