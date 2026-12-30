package se.lofkvist.minibroker.broker.api;

import java.sql.SQLException;

import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import se.lofkvist.minibroker.broker.Users;
import se.lofkvist.minibroker.broker.domain.User;
import se.lofkvist.minibroker.broker.security.TokenIssuer;

// Registering and logging in; both open to anyone. A login returns a bearer token for
// every other request.
@RestController
class UserController {

    private final Users users;
    private final TokenIssuer tokenIssuer;

    UserController(Users users, TokenIssuer tokenIssuer) {
        this.users = users;
        this.tokenIssuer = tokenIssuer;
    }

    // No role field: every registered user is a CUSTOMER.
    record RegisterRequest(String username, String password) {
    }

    record UserCreated(long userId) {
    }

    record TokenRequest(String username, String password) {
    }

    // expiresIn is in seconds. Send the token as "Authorization: Bearer <token>".
    record TokenResponse(String token, String tokenType, long expiresIn) {
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    UserCreated register(@RequestBody RegisterRequest request) throws SQLException {
        return new UserCreated(users.registerCustomer(request.username(), request.password()));
    }

    @PostMapping("/auth/token")
    TokenResponse token(@RequestBody TokenRequest request) throws SQLException {
        User user = users.authenticate(request.username(), request.password())
                .orElseThrow(() -> new BadCredentialsException("Invalid username or password"));
        return new TokenResponse(tokenIssuer.issue(user), "Bearer", TokenIssuer.LIFETIME_SECONDS);
    }
}
