package se.lofkvist.minibroker.broker;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.springframework.security.crypto.password.PasswordEncoder;

import se.lofkvist.minibroker.broker.domain.Role;
import se.lofkvist.minibroker.broker.domain.User;
import se.lofkvist.minibroker.broker.repository.UserRepository;

// The people who log in: registering customers, checking passwords, and the operator
// configured at startup.
public class Users {

    public static final String OPERATOR_USERNAME = "operator";

    private static final Pattern USERNAME = Pattern.compile("[a-z0-9._-]{3,32}");
    private static final int MIN_PASSWORD_BYTES = 12;
    // BCrypt reads at most 72 bytes and ignores the rest without telling.
    private static final int MAX_PASSWORD_BYTES = 72;

    private final DataSource dataSource;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    // Checked against when the username is unknown, so that a login takes as long
    // whether the user exists or not.
    private final String unknownUserHash;

    public Users(DataSource dataSource, UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.dataSource = dataSource;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.unknownUserHash = passwordEncoder.encode("no user has this password");
    }

    // Registration is open to anyone and always gives a CUSTOMER. Returns the user id.
    public long registerCustomer(String username, String password) throws SQLException {
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw new IllegalArgumentException(
                    "Username must be 3 to 32 characters from a-z, 0-9, '.', '_' and '-', was " + username);
        }
        checkPassword(password);

        String hash = passwordEncoder.encode(password);
        try (Connection conn = dataSource.getConnection()) {
            return userRepository.insertUser(conn, username, hash, Role.CUSTOMER);
        }
    }

    // The user, if the password is theirs. Empty for a wrong password and an unknown
    // username alike.
    public Optional<User> authenticate(String username, String password) throws SQLException {
        if (username == null || password == null) {
            return Optional.empty();
        }
        Optional<User> user;
        try (Connection conn = dataSource.getConnection()) {
            user = userRepository.findByUsername(conn, username);
        }
        String hash = user.map(User::passwordHash).orElse(unknownUserHash);
        boolean matches = passwordEncoder.matches(password, hash);
        return matches ? user : Optional.empty();
    }

    // Called at startup with the configured password, which replaces any earlier one.
    public void saveOperator(String password) throws SQLException {
        checkPassword(password);
        String hash = passwordEncoder.encode(password);
        try (Connection conn = dataSource.getConnection()) {
            if (!userRepository.saveOperator(conn, OPERATOR_USERNAME, hash)) {
                throw new IllegalStateException("The username " + OPERATOR_USERNAME + " belongs to a CUSTOMER");
            }
        }
    }

    private static void checkPassword(String password) {
        if (password == null) {
            throw new IllegalArgumentException("Password must not be null");
        }
        int bytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (bytes < MIN_PASSWORD_BYTES || bytes > MAX_PASSWORD_BYTES) {
            throw new IllegalArgumentException("Password must be " + MIN_PASSWORD_BYTES + " to "
                    + MAX_PASSWORD_BYTES + " bytes long, was " + bytes);
        }
    }
}
