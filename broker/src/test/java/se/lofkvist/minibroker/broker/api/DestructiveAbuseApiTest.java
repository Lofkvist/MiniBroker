package se.lofkvist.minibroker.broker.api;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.ClassMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.jayway.jsonpath.JsonPath;

import se.lofkvist.minibroker.broker.TestcontainersConfiguration;

// One customer's request that must not break the system for every other customer. Each test
// states the safe behaviour, so a failure is a weakness. A successful attack leaves the
// sequencer stopped or the EXTERNAL account unusable, so each test gets a fresh application
// context, and with it a fresh database and journal.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@DirtiesContext(classMode = ClassMode.AFTER_EACH_TEST_METHOD)
class DestructiveAbuseApiTest {

    // The journal stores strings with writeUTF, which holds at most this many bytes.
    private static final int JOURNAL_STRING_LIMIT = 65_535;

    @Autowired
    MockMvc mockMvc;

    static long nextId = 1;

    @Test
    void tooLongClientOrderIdDoesNotStopTradingForEveryone() throws Exception {
        String symbol = createInstrument("VICTIM-" + nextId++);
        long attacker = createCustomerWithCash(100_000);
        long victim = createCustomerWithCash(100_000);

        int attack = placeOrder(attacker, "x".repeat(JOURNAL_STRING_LIMIT + 1), symbol, 1).andReturn()
                .getResponse().getStatus();
        int afterwards = placeOrder(victim, reference(), symbol, 1).andReturn().getResponse().getStatus();

        assertAll(
                () -> assertEquals(400, attack, "the attacking order"),
                () -> assertEquals(201, afterwards, "an ordinary order placed afterwards"));
    }

    @Test
    void tooLongSymbolDoesNotStopTradingForEveryone() throws Exception {
        String longSymbol = "S".repeat(JOURNAL_STRING_LIMIT + 1);
        int created = createInstrumentRequest(longSymbol).andReturn().getResponse().getStatus();
        long attacker = createCustomerWithCash(100_000);
        long victim = createCustomerWithCash(100_000);
        String symbol = createInstrument("VICTIM-" + nextId++);

        if (created == 201) {
            placeOrder(attacker, reference(), longSymbol, 1).andReturn();
        }
        int afterwards = placeOrder(victim, reference(), symbol, 1).andReturn().getResponse().getStatus();

        assertAll(
                () -> assertEquals(400, created, "creating the instrument"),
                () -> assertEquals(201, afterwards, "an ordinary order placed afterwards"));
    }

    @Test
    void hugeDepositDoesNotBlockOtherCustomersDeposits() throws Exception {
        long attacker = createCustomer();
        long victim = createCustomer();

        int attack = deposit(attacker, Long.MAX_VALUE).andReturn().getResponse().getStatus();
        int afterwards = deposit(victim, 100).andReturn().getResponse().getStatus();

        assertAll(
                () -> assertEquals(400, attack, "the huge deposit"),
                () -> assertEquals(201, afterwards, "an ordinary deposit made afterwards"));
    }

    ApiAuth auth;

    @BeforeEach
    void logIn() {
        auth = new ApiAuth(mockMvc);
    }

    // ---- Helpers ----------------------------------------------------------------

    private ResultActions post(String path, String json) throws Exception {
        return mockMvc.perform(auth.withToken(MockMvcRequestBuilders.post(path), "POST", path)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    // A BUY LIMIT at 100.
    private ResultActions placeOrder(long accountId, String clientOrderId, String symbol, long quantity)
            throws Exception {
        return post("/accounts/" + accountId + "/orders", """
                {"clientOrderId": "%s", "symbol": "%s", "side": "BUY", "orderType": "LIMIT",
                 "price": 100, "quantity": %d}
                """.formatted(clientOrderId, symbol, quantity));
    }

    private ResultActions deposit(long accountId, long amount) throws Exception {
        return post("/accounts/" + accountId + "/deposits", """
                {"amount": %d, "externalReference": "%s"}
                """.formatted(amount, reference()));
    }

    private long createCustomer() throws Exception {
        String body = post("/accounts", """
                {"type": "CUSTOMER", "label": "Customer"}
                """).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.accountId")).longValue();
    }

    private long createCustomerWithCash(long amount) throws Exception {
        long accountId = createCustomer();
        deposit(accountId, amount).andExpect(status().isCreated());
        return accountId;
    }

    private String createInstrument(String symbol) throws Exception {
        createInstrumentRequest(symbol).andExpect(status().isCreated());
        return symbol;
    }

    private ResultActions createInstrumentRequest(String symbol) throws Exception {
        return post("/instruments", """
                {"symbol": "%s", "name": "Test instrument", "tickSize": 1, "lotSize": 1}
                """.formatted(symbol));
    }

    private static String reference() {
        return "destructive-" + nextId++;
    }
}
