package se.lofkvist.minibroker.broker.api;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.jayway.jsonpath.JsonPath;

import se.lofkvist.minibroker.broker.TestcontainersConfiguration;
import se.lofkvist.minibroker.broker.domain.Account;
import se.lofkvist.minibroker.broker.repository.AccountRepository;

// Requests an attacker could send, and what must happen to them. Each test states the safe
// behaviour, so a failure is a weakness. None of these leave the shared database or the
// sequencer unusable, so the class shares the application context with the other API tests;
// the ones that would are in DestructiveAbuseApiTest. Each test uses its own accounts and
// instruments.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AbuseApiTest {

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

    // ---- Numbers that overflow --------------------------------------------------

    @Test
    void buyWhoseCostOverflowsALongReturns400() throws Exception {
        long accountId = createCustomerWithCash(100_000);
        String symbol = createInstrument();

        // 10^12 öre x 10^10 shares = 10^22, beyond a long's 9.2 x 10^18.
        placeOrder(accountId, symbol, "BUY", "LIMIT", "1000000000000", 10_000_000_000L)
                .andExpect(status().isBadRequest());
    }

    @Test
    void transferInLargeEnoughToOverflowLaterIsRejected() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();

        // Two of these would overflow the position.
        transferIn(accountId, symbol, Long.MAX_VALUE / 2 + 1)
                .andExpect(status().isBadRequest());
    }

    @Test
    void sellAboveTheHighestPriceIsRejected() throws Exception {
        String symbol = createInstrument();
        long seller = createCustomer();
        transferIn(seller, symbol, 1).andExpect(status().isCreated());

        placeOrder(seller, symbol, "SELL", "LIMIT", String.valueOf(Long.MAX_VALUE), 1)
                .andExpect(status().isBadRequest());
    }

    @Test
    void sellAtTheHighestPriceDoesNotBreakMarketBuys() throws Exception {
        String symbol = createInstrument();
        long seller = createCustomer();
        transferIn(seller, symbol, 1).andExpect(status().isCreated());
        long buyer = createCustomerWithCash(100_000);
        placeOrder(seller, symbol, "SELL", "LIMIT", "1000000000", 1)
                .andExpect(status().isCreated());

        // The buyer cannot afford it, which is a 400; the band calculation must not overflow into a 500.
        placeOrder(buyer, symbol, "BUY", "MARKET", "null", 1)
                .andExpect(status().isBadRequest());
    }

    // ---- Numbers that are silently changed --------------------------------------

    @Test
    void fractionalDepositIsRejectedNotRounded() throws Exception {
        long accountId = createCustomer();

        post("/accounts/" + accountId + "/deposits", """
                {"amount": 100.99, "externalReference": "%s"}
                """.formatted(reference()))
                .andExpect(status().isBadRequest());

        assertEquals(0, account(accountId).cash());
    }

    @Test
    void fractionalPriceIsRejectedNotRounded() throws Exception {
        long accountId = createCustomerWithCash(100_000);
        String symbol = createInstrument();

        placeOrder(accountId, symbol, "BUY", "LIMIT", "100.5", 10)
                .andExpect(status().isBadRequest());
    }

    // ---- Accounts a client must not create ---------------------------------------

    @Test
    void clientCannotCreateABrokerAccount() throws Exception {
        post("/accounts", """
                {"type": "BROKER", "label": "Mine now"}
                """)
                .andExpect(status().isBadRequest());
    }

    @Test
    void clientCannotCreateASecondExternalAccount() throws Exception {
        MvcResult result = post("/accounts", """
                {"type": "EXTERNAL", "label": "Fake bank"}
                """).andReturn();

        assertAll(
                () -> assertTrue(result.getResponse().getStatus() >= 400 && result.getResponse().getStatus() < 500,
                        "status was " + result.getResponse().getStatus()),
                () -> assertEquals(1, countAccounts("EXTERNAL")));
    }

    // ---- Requests that try to reach someone else's account -----------------------

    @Test
    void accountIdInAnOrderBodyIsIgnored() throws Exception {
        long attacker = createCustomerWithCash(100_000);
        long victim = createCustomerWithCash(100_000);
        String symbol = createInstrument();

        MvcResult placed = post("/accounts/" + attacker + "/orders", """
                {"accountId": %d, "clientOrderId": "%s", "symbol": "%s", "side": "BUY", "orderType": "LIMIT",
                 "price": 100, "quantity": 10}
                """.formatted(victim, reference(), symbol))
                .andExpect(status().isCreated())
                .andReturn();

        assertEquals("/accounts/" + attacker + "/orders/" + id(placed, "$.orderId"),
                placed.getResponse().getHeader("Location"));
        assertEquals(0, account(victim).reservedCash());
    }

    // ---- Symbols that do not fit in a URL ----------------------------------------

    @Test
    void symbolWithASpaceIsEitherCreatedOrNotCreatedNotHalfway() throws Exception {
        String symbol = "BAD " + nextId++;

        MvcResult created = createInstrument(symbol).andReturn();

        // A rejected request must not have stored the instrument anyway.
        if (created.getResponse().getStatus() != 201) {
            assertEquals(0, countInstruments(symbol), "rejected with: " + created.getResponse().getContentAsString());
        }
    }

    @Test
    void symbolWithASlashGetsALocationThatWorks() throws Exception {
        String symbol = "BAD/" + nextId++;

        MvcResult created = createInstrument(symbol).andReturn();

        if (created.getResponse().getStatus() == 201) {
            get(created.getResponse().getHeader("Location")).andExpect(status().isOk());
        } else {
            assertEquals(400, created.getResponse().getStatus());
        }
    }

    // ---- Racing requests --------------------------------------------------------

    @Test
    void parallelBuysCannotReserveMoreThanTheCash() throws Exception {
        long accountId = createCustomerWithCash(1_000);
        String symbol = createInstrument();

        // Ten buys of 10 at 100, each needing all 1000 öre.
        List<Integer> statuses = inParallel(10, i -> placeOrder(accountId, symbol, "BUY", "LIMIT", "100", 10)
                .andReturn().getResponse().getStatus());

        assertEquals(1, statuses.stream().filter(s -> s == 201).count(), "statuses " + statuses);
        assertEquals(1_000, account(accountId).reservedCash());
    }

    @Test
    void parallelSellsCannotReserveMoreThanTheShares() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();
        transferIn(accountId, symbol, 10).andExpect(status().isCreated());

        List<Integer> statuses = inParallel(10, i -> placeOrder(accountId, symbol, "SELL", "LIMIT", "100", 10)
                .andReturn().getResponse().getStatus());

        assertEquals(1, statuses.stream().filter(s -> s == 201).count(), "statuses " + statuses);
    }

    @Test
    void tradesBookedInOppositeDirectionsAtOnceAllSucceed() throws Exception {
        // Booking a trade updates the buyer's rows, then the seller's. Two accounts trading
        // with each other in both directions at once lock the same rows in opposite orders.
        // Even threads have a sell aSells to b, odd threads have b sell bSells to a.
        int threads = 8;
        int rounds = 60;
        long a = createCustomerWithCash(100_000_000);
        long b = createCustomerWithCash(100_000_000);
        String aSells = createInstrument();
        String bSells = createInstrument();
        transferIn(a, aSells, threads * rounds).andExpect(status().isCreated());
        transferIn(b, bSells, threads * rounds).andExpect(status().isCreated());

        List<List<Integer>> statuses = inParallel(threads, thread -> {
            boolean even = thread % 2 == 0;
            long seller = even ? a : b;
            long buyer = even ? b : a;
            String symbol = even ? aSells : bSells;
            List<Integer> mine = new ArrayList<>();
            for (int round = 0; round < rounds; round++) {
                mine.add(placeOrder(seller, symbol, "SELL", "LIMIT", "100", 1).andReturn().getResponse().getStatus());
                mine.add(placeOrder(buyer, symbol, "BUY", "LIMIT", "100", 1).andReturn().getResponse().getStatus());
            }
            return mine;
        });

        List<Integer> failed = statuses.stream().flatMap(List::stream).filter(s -> s != 201).toList();
        assertAll(
                () -> assertEquals(List.of(), failed, "requests that did not succeed"),
                () -> assertEquals(0, countOrdersWithoutSequence(a, b),
                        "orders the database is missing a booking for"));
    }

    // ---- Helpers ----------------------------------------------------------------

    private interface Task<T> {
        T run(int index) throws Exception;
    }

    // Starts all tasks together and returns their results in task order.
    private static <T> List<T> inParallel(int count, Task<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(count);
        try {
            List<Callable<T>> calls = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int index = i;
                calls.add(() -> task.run(index));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : pool.invokeAll(calls)) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private ResultActions get(String path) throws Exception {
        return mockMvc.perform(auth.withToken(MockMvcRequestBuilders.get(path), "GET", path));
    }

    private ResultActions post(String path, String json) throws Exception {
        return mockMvc.perform(auth.withToken(MockMvcRequestBuilders.post(path), "POST", path)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    // price is the JSON text of the price, so "null" leaves it out.
    private ResultActions placeOrder(long accountId, String symbol, String side, String orderType, String price,
            long quantity) throws Exception {
        return post("/accounts/" + accountId + "/orders", """
                {"clientOrderId": "%s", "symbol": "%s", "side": "%s", "orderType": "%s",
                 "price": %s, "quantity": %d}
                """.formatted(reference(), symbol, side, orderType, price, quantity));
    }

    private ResultActions transferIn(long accountId, String symbol, long quantity) throws Exception {
        return post("/accounts/" + accountId + "/transfers-in", """
                {"symbol": "%s", "quantity": %d, "cost": 0, "externalReference": "%s"}
                """.formatted(symbol, quantity, reference()));
    }

    private long createCustomer() throws Exception {
        return id(post("/accounts", """
                {"type": "CUSTOMER", "label": "Customer"}
                """).andExpect(status().isCreated()).andReturn(), "$.accountId");
    }

    private long createCustomerWithCash(long amount) throws Exception {
        long accountId = createCustomer();
        post("/accounts/" + accountId + "/deposits", """
                {"amount": %d, "externalReference": "%s"}
                """.formatted(amount, reference())).andExpect(status().isCreated());
        return accountId;
    }

    private String createInstrument() throws Exception {
        String symbol = "ABUSE-" + nextId++;
        createInstrument(symbol).andExpect(status().isCreated());
        return symbol;
    }

    private ResultActions createInstrument(String symbol) throws Exception {
        return post("/instruments", """
                {"symbol": "%s", "name": "Test instrument", "tickSize": 1, "lotSize": 1}
                """.formatted(symbol));
    }

    private static synchronized String reference() {
        return "abuse-api-" + nextId++;
    }

    private static long id(MvcResult result, String path) throws Exception {
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), path)).longValue();
    }

    private Account account(long accountId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return new AccountRepository().findById(conn, accountId).orElseThrow();
        }
    }

    private long countAccounts(String type) throws SQLException {
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM accounts WHERE account_type = ?")) {
            ps.setString(1, type);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private long countInstruments(String symbol) throws SQLException {
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM instruments WHERE symbol = ?")) {
            ps.setString(1, symbol);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private long countOrdersWithoutSequence(long a, long b) throws SQLException {
        String sql = "SELECT count(*) FROM orders WHERE account_id IN (?, ?) AND sequence IS NULL";
        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, a);
            ps.setLong(2, b);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}
