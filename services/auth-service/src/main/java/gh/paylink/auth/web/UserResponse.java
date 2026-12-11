package gh.paylink.auth.web;

import gh.paylink.auth.users.UserAccount;
import java.util.List;
import java.util.UUID;

/** {@code id} is the {@code sub} of this user's tokens. */
public record UserResponse(UUID id, String username, List<String> roles) {

    static UserResponse from(UserAccount user) {
        return new UserResponse(user.id(), user.username(),
                user.roles().stream().map(Enum::name).sorted().toList());
    }
}
