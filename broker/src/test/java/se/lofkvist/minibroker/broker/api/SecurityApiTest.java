package se.lofkvist.minibroker.broker.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import se.lofkvist.minibroker.broker.TestcontainersConfiguration;
import se.lofkvist.minibroker.broker.domain.Account;
import se.lofkvist.minibroker.broker.repository.AccountRepository;

// Attempts to get past the login or into someone else's account. Each test states the safe
// behaviour, so a failure is a weakness. Shares the application context, and so the
// database, with the other API tests; each test registers its own users.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SecurityApiTest {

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

    // ---- Requests without a valid token -----------------------------------------

    @Test
    void requestWithoutATokenReturns401() throws Exception {
        mockMvc.perform(post("/accounts", "{\"type\": \"CUSTOMER\", \"label\": \"ISK\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("A valid bearer token is required"));
    }

    @Test
    void malformedTokenReturns401() throws Exception {
        perform(get("/accounts/1"), "not-a-jwt")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("A valid bearer token is required"));
    }

    @Test
    void tokenSignedWithTheRightKeyIsAccepted() throws Exception {
        // The control for the forged tokens below: built the same way, with the real key.
        User user = registerUser();
        long accountId = createAccount(user.token());

        perform(get("/accounts/" + accountId),
                sign(TestcontainersConfiguration.JWT_SECRET, user.userId(), "CUSTOMER", inAnHour()))
                .andExpect(status().isOk());
    }

    @Test
    void expiredTokenReturns401() throws Exception {
        User user = registerUser();
        long accountId = createAccount(user.token());
        // Past the minute of clock skew that token checks allow.
        Instant fiveMinutesAgo = Instant.now().minusSeconds(300);

        perform(get("/accounts/" + accountId),
                sign(TestcontainersConfiguration.JWT_SECRET, user.userId(), "CUSTOMER", fiveMinutesAgo))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void tokenSignedWithAnotherKeyReturns401() throws Exception {
        String forged = sign("an-attackers-own-secret-of-thirty-two-bytes", 1, "OPERATOR", inAnHour());

        perform(post("/instruments", instrumentJson(symbol())), forged)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unsignedTokenReturns401() throws Exception {
        // alg "none": a header and claims with no signature, which a careless check accepts.
        String header = base64Url("{\"alg\":\"none\",\"typ\":\"JWT\"}");
        String claims = base64Url("{\"sub\":\"1\",\"role\":\"OPERATOR\",\"exp\":"
                + inAnHour().getEpochSecond() + "}");

        perform(post("/instruments", instrumentJson(symbol())), header + "." + claims + ".")
                .andExpect(status().isUnauthorized());
    }

    @Test
    void tokenWithItsClaimsSwappedReturns401() throws Exception {
        User attacker = registerUser();
        User victim = registerUser();
        long victimAccount = createAccount(victim.token());
        // The attacker's signature, with the victim's id put in the claims.
        String[] parts = attacker.token().split("\\.");
        String claims = base64Url("{\"sub\":\"" + victim.userId() + "\",\"role\":\"CUSTOMER\",\"exp\":"
                + inAnHour().getEpochSecond() + "}");

        perform(get("/accounts/" + victimAccount), parts[0] + "." + claims + "." + parts[2])
                .andExpect(status().isUnauthorized());
    }

    // ---- Someone else's account -------------------------------------------------

    @Test
    void anotherUsersAccountLooksLikeAMissingOne() throws Exception {
        User owner = registerUser();
        User attacker = registerUser();
        long accountId = createAccount(owner.token());

        // The same answer for both, so account ids of other users are not revealed.
        perform(get("/accounts/" + accountId), attacker.token())
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Access denied"));
        perform(get("/accounts/999999"), attacker.token())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Access denied"));
    }

    @Test
    void cashCannotBeWithdrawnFromAnotherUsersAccount() throws Exception {
        User owner = registerUser();
        User attacker = registerUser();
        long accountId = createAccount(owner.token());
        deposit(owner.token(), accountId, 100_000);

        perform(post("/accounts/" + accountId + "/withdrawals",
                "{\"amount\": 100000, \"externalReference\": \"%s\"}".formatted(reference())), attacker.token())
                .andExpect(status().isForbidden());

        assertEquals(100_000, account(accountId).cash());
    }

    @Test
    void ordersCannotBePlacedForAnotherUsersAccount() throws Exception {
        User owner = registerUser();
        User attacker = registerUser();
        long accountId = createAccount(owner.token());
        deposit(owner.token(), accountId, 100_000);
        String symbol = createInstrument();

        perform(post("/accounts/" + accountId + "/orders", orderJson(symbol)), attacker.token())
                .andExpect(status().isForbidden());

        assertEquals(0, account(accountId).reservedCash());
    }

    @Test
    void anotherUsersOrdersCannotBeListedReadOrCancelled() throws Exception {
        User owner = registerUser();
        User attacker = registerUser();
        long accountId = createAccount(owner.token());
        deposit(owner.token(), accountId, 100_000);
        String symbol = createInstrument();
        MvcResult placed = perform(post("/accounts/" + accountId + "/orders", orderJson(symbol)), owner.token())
                .andExpect(status().isCreated())
                .andReturn();
        long orderId = ((Number) JsonPath.read(placed.getResponse().getContentAsString(), "$.orderId")).longValue();
        String order = "/accounts/" + accountId + "/orders/" + orderId;

        perform(get("/accounts/" + accountId + "/orders"), attacker.token()).andExpect(status().isForbidden());
        perform(get(order), attacker.token()).andExpect(status().isForbidden());
        perform(MockMvcRequestBuilders.delete(order), attacker.token()).andExpect(status().isForbidden());

        perform(get(order), owner.token())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NEW"));
    }

    @Test
    void operatorCannotReachCustomerAccounts() throws Exception {
        User owner = registerUser();
        long accountId = createAccount(owner.token());

        perform(get("/accounts/" + accountId), auth.operatorToken())
                .andExpect(status().isForbidden());
    }

    // ---- Roles ------------------------------------------------------------------

    @Test
    void customerCannotCreateInstruments() throws Exception {
        perform(post("/instruments", instrumentJson(symbol())), auth.customerToken())
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Access denied"));
    }

    @Test
    void marketDataIsPublic() throws Exception {
        String symbol = createInstrument();

        mockMvc.perform(get("/instruments/" + symbol)).andExpect(status().isOk());
        mockMvc.perform(get("/instruments/" + symbol + "/book")).andExpect(status().isOk());
    }

    // ---- Helpers ----------------------------------------------------------------

    private record User(long userId, String token) {
    }

    private User registerUser() throws Exception {
        String username = "security-" + nextId++ + "-" + System.nanoTime() % 1_000_000;
        String password = "password-of-" + username;
        MvcResult registered = auth.register(username, password).andExpect(status().isCreated()).andReturn();
        long userId = ((Number) JsonPath.read(registered.getResponse().getContentAsString(), "$.userId"))
                .longValue();
        return new User(userId, auth.login(username, password));
    }

    private long createAccount(String token) throws Exception {
        MvcResult result = perform(post("/accounts", "{\"type\": \"CUSTOMER\", \"label\": \"ISK\"}"), token)
                .andExpect(status().isCreated())
                .andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.accountId")).longValue();
    }

    private void deposit(String token, long accountId, long amount) throws Exception {
        perform(post("/accounts/" + accountId + "/deposits",
                "{\"amount\": %d, \"externalReference\": \"%s\"}".formatted(amount, reference())), token)
                .andExpect(status().isCreated());
    }

    private String createInstrument() throws Exception {
        String symbol = symbol();
        perform(post("/instruments", instrumentJson(symbol)), auth.operatorToken()).andExpect(status().isCreated());
        return symbol;
    }

    // An HS256 token with the claims the broker issues: the user id as subject, and the role.
    private static String sign(String secret, long userId, String role, Instant expiresAt) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(Long.toString(userId))
                .claim("role", role)
                .issueTime(Date.from(expiresAt.minusSeconds(3600)))
                .expirationTime(Date.from(expiresAt))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }

    private static String base64Url(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static Instant inAnHour() {
        return Instant.now().plusSeconds(3600);
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, String token) throws Exception {
        return mockMvc.perform(ApiAuth.bearer(request, token));
    }

    private static MockHttpServletRequestBuilder get(String path) {
        return MockMvcRequestBuilders.get(path);
    }

    private static MockHttpServletRequestBuilder post(String path, String json) {
        return MockMvcRequestBuilders.post(path).contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private static String instrumentJson(String symbol) {
        return "{\"symbol\": \"%s\", \"name\": \"Test instrument\", \"tickSize\": 1, \"lotSize\": 1}"
                .formatted(symbol);
    }

    private static String orderJson(String symbol) {
        return """
                {"clientOrderId": "%s", "symbol": "%s", "side": "BUY", "orderType": "LIMIT",
                 "price": 100, "quantity": 10}
                """.formatted(reference(), symbol);
    }

    private static String symbol() {
        return "SEC-" + nextId++;
    }

    private static String reference() {
        return "security-test-" + nextId++ + "-" + System.nanoTime();
    }

    private Account account(long accountId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return new AccountRepository().findById(conn, accountId).orElseThrow();
        }
    }
}
