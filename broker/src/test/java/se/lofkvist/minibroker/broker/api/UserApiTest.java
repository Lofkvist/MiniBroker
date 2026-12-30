package se.lofkvist.minibroker.broker.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.jayway.jsonpath.JsonPath;

import se.lofkvist.minibroker.broker.TestcontainersConfiguration;

// Registering and logging in through MockMvc. Shares the application context, and so the
// database, with the other API tests; each test uses its own usernames.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class UserApiTest {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    DataSource dataSource;

    static long nextId = 1;

    ApiAuth auth;

    @BeforeEach
    void logIn() {
        auth = new ApiAuth(mockMvc);
    }

    // ---- Registering ------------------------------------------------------------

    @Test
    void registrationReturns201WithTheUserId() throws Exception {
        auth.register(username(), "a-long-enough-password")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userId").isNumber())
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    @Test
    void passwordIsStoredAsABcryptHashNotAsText() throws Exception {
        String username = username();
        auth.register(username, "a-long-enough-password").andExpect(status().isCreated());

        String hash = passwordHash(username);
        assertTrue(hash.startsWith("$2"), "not a BCrypt hash: " + hash);
        assertFalse(hash.contains("a-long-enough-password"));
    }

    @Test
    void duplicateUsernameReturns409() throws Exception {
        String username = username();
        auth.register(username, "a-long-enough-password").andExpect(status().isCreated());

        auth.register(username, "another-long-password")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Conflicts with existing data"));
    }

    @Test
    void invalidUsernameReturns400() throws Exception {
        String rule = "Username must be 3 to 32 characters from a-z, 0-9, '.', '_' and '-', was ";

        auth.register("ab", "a-long-enough-password")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(rule + "ab"));
        auth.register("Upper", "a-long-enough-password")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(rule + "Upper"));
        auth.register("a".repeat(33), "a-long-enough-password")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(rule + "a".repeat(33)));
    }

    @Test
    void passwordOutsideTheLimitsReturns400WithoutEchoingIt() throws Exception {
        auth.register(username(), "short")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Password must be 12 to 72 bytes long, was 5"));
        // BCrypt reads at most 72 bytes; a longer password would be cut off silently.
        auth.register(username(), "p".repeat(73))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Password must be 12 to 72 bytes long, was 73"));
    }

    @Test
    void registrationWithoutFieldsReturns400() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/users")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void clientCannotRegisterAsOperator() throws Exception {
        String username = username();
        mockMvc.perform(MockMvcRequestBuilders.post("/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username": "%s", "password": "a-long-enough-password", "role": "OPERATOR"}
                                """.formatted(username)))
                .andExpect(status().isCreated());

        assertEquals("CUSTOMER", role(username));
    }

    // ---- Logging in -------------------------------------------------------------

    @Test
    void loginReturnsATokenValidForAnHour() throws Exception {
        String username = username();
        auth.register(username, "a-long-enough-password").andExpect(status().isCreated());

        MvcResult result = auth.requestToken(username, "a-long-enough-password")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiresIn").value(3600))
                .andReturn();

        String token = JsonPath.read(result.getResponse().getContentAsString(), "$.token");
        assertEquals(3, token.split("\\.").length, "a JWT is header.payload.signature");
    }

    @Test
    void wrongPasswordAndUnknownUserGetTheSame401() throws Exception {
        String username = username();
        auth.register(username, "a-long-enough-password").andExpect(status().isCreated());

        // The same answer for both, so the login cannot be used to find out which usernames exist.
        auth.requestToken(username, "the-wrong-password")
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Invalid username or password"));
        auth.requestToken(username(), "a-long-enough-password")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid username or password"));
    }

    @Test
    void operatorConfiguredAtStartupCanLogIn() throws Exception {
        auth.requestToken("operator", TestcontainersConfiguration.OPERATOR_PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isString());
    }

    // ---- Helpers ----------------------------------------------------------------

    private static String username() {
        return "user-api-" + nextId++ + "-" + System.nanoTime() % 1_000_000;
    }

    private String passwordHash(String username) throws SQLException {
        return column("password_hash", username);
    }

    private String role(String username) throws SQLException {
        return column("role", username);
    }

    private String column(String column, String username) throws SQLException {
        String sql = "SELECT " + column + " FROM users WHERE username = ?";
        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }
}
