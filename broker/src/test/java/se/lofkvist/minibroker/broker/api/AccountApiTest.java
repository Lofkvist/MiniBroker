package se.lofkvist.minibroker.broker.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
import se.lofkvist.minibroker.broker.domain.Position;
import se.lofkvist.minibroker.broker.repository.AccountRepository;
import se.lofkvist.minibroker.broker.repository.PositionRepository;

// Creating and reading accounts, deposits, withdrawals and securities transfers, through
// MockMvc. Shares the application context, and so the database, with the other API tests;
// each test uses its own accounts, symbols and external references.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AccountApiTest {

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

    // ---- Accounts ---------------------------------------------------------------

    @Test
    void createdAccountReturns201WithItsLocation() throws Exception {
        MvcResult result = post("/accounts", """
                {"type": "CUSTOMER", "label": "ISK"}
                """)
                .andExpect(status().isCreated())
                .andReturn();

        long accountId = ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.accountId"))
                .longValue();
        assertEquals("/accounts/" + accountId, result.getResponse().getHeader("Location"));
        assertEquals(0, account(accountId).cash());
    }

    @Test
    void accountWithoutTypeReturns400() throws Exception {
        post("/accounts", """
                {"label": "ISK"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Account type must not be null"));
    }

    @Test
    void unknownAccountTypeReturns400() throws Exception {
        post("/accounts", """
                {"type": "SAVINGS", "label": "ISK"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
    }

    // ---- Deposits ---------------------------------------------------------------

    @Test
    void depositReturns201AndCreditsTheAccount() throws Exception {
        long accountId = createCustomer();

        post("/accounts/" + accountId + "/deposits", """
                {"amount": 100000, "externalReference": "%s"}
                """.formatted(reference()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.transactionId").isNumber());

        assertEquals(100_000, account(accountId).cash());
    }

    @Test
    void depositToUnknownAccountReturns403() throws Exception {
        post("/accounts/999999/deposits", """
                {"amount": 100000, "externalReference": "%s"}
                """.formatted(reference()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Access denied"));
    }

    @Test
    void nonPositiveDepositReturns400() throws Exception {
        long accountId = createCustomer();

        post("/accounts/" + accountId + "/deposits", """
                {"amount": 0, "externalReference": "%s"}
                """.formatted(reference()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Deposit amount must be positive, was 0"));
    }

    @Test
    void repeatedBankReferenceReturns409AndBooksOnce() throws Exception {
        long accountId = createCustomer();
        String body = """
                {"amount": 100000, "externalReference": "%s"}
                """.formatted(reference());
        post("/accounts/" + accountId + "/deposits", body).andExpect(status().isCreated());

        post("/accounts/" + accountId + "/deposits", body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Conflicts with existing data"));

        assertEquals(100_000, account(accountId).cash());
    }

    // ---- Withdrawals ------------------------------------------------------------

    @Test
    void withdrawalReturns201AndPaysBackThroughExternal() throws Exception {
        long accountId = createCustomer();
        deposit(accountId, 100_000);

        MvcResult result = withdraw(accountId, 30_000, reference())
                .andExpect(status().isCreated())
                .andReturn();

        long transactionId = ((Number) JsonPath.read(result.getResponse().getContentAsString(),
                "$.transactionId")).longValue();
        assertEquals(70_000, account(accountId).cash());
        assertEquals(List.of(-30_000L, 30_000L), ledgerAmounts(transactionId)); // customer, then EXTERNAL
    }

    @Test
    void withdrawalAboveSpendableReturns400AndChangesNothing() throws Exception {
        long accountId = createCustomer();
        deposit(accountId, 1_000);

        withdraw(accountId, 1_050, reference())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail")
                        .value("Insufficient funds: withdrawal needs 1050 öre, spendable is 1000 öre"));

        assertEquals(1_000, account(accountId).cash());
    }

    @Test
    void cashReservedByAnOpenBuyCannotBeWithdrawn() throws Exception {
        long accountId = createCustomer();
        deposit(accountId, 1_000);
        String symbol = createInstrument();
        // 10 shares at 100 reserve all 1000 öre.
        post("/accounts/" + accountId + "/orders", """
                {"clientOrderId": "%s", "symbol": "%s", "side": "BUY", "orderType": "LIMIT",
                 "price": 100, "quantity": 10}
                """.formatted(reference(), symbol)).andExpect(status().isCreated());

        withdraw(accountId, 1, reference())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail")
                        .value("Insufficient funds: withdrawal needs 1 öre, spendable is 0 öre"));

        assertEquals(1_000, account(accountId).cash());
        assertEquals(1_000, account(accountId).reservedCash());
    }

    @Test
    void repeatedWithdrawalReferenceReturns409AndPaysOnce() throws Exception {
        long accountId = createCustomer();
        deposit(accountId, 100_000);
        String reference = reference();
        withdraw(accountId, 10_000, reference).andExpect(status().isCreated());

        withdraw(accountId, 10_000, reference)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Conflicts with existing data"));

        assertEquals(90_000, account(accountId).cash());
    }

    @Test
    void nonPositiveWithdrawalReturns400() throws Exception {
        long accountId = createCustomer();
        deposit(accountId, 100_000);

        withdraw(accountId, 0, reference())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Withdrawal amount must be positive, was 0"));
        withdraw(accountId, -5, reference())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Withdrawal amount must be positive, was -5"));

        assertEquals(100_000, account(accountId).cash());
    }

    @Test
    void withdrawalFromUnknownAccountReturns403() throws Exception {
        withdraw(999_999, 100, reference())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Access denied"));
    }

    @Test
    void parallelWithdrawalsOfTheWholeBalancePayOnce() throws Exception {
        long accountId = createCustomer();
        deposit(accountId, 1_000);

        // Ten withdrawals at once, each of all 1000 öre. Locked, the others wait and then
        // see 0 öre spendable; unlocked, they would all see 1000 and fail on a CHECK instead.
        ExecutorService pool = Executors.newFixedThreadPool(10);
        List<MvcResult> results = new ArrayList<>();
        try {
            List<Callable<MvcResult>> calls = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                String reference = reference();
                calls.add(() -> withdraw(accountId, 1_000, reference).andReturn());
            }
            for (Future<MvcResult> future : pool.invokeAll(calls)) {
                results.add(future.get());
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, results.stream().filter(r -> r.getResponse().getStatus() == 201).count());
        for (MvcResult result : results) {
            if (result.getResponse().getStatus() != 201) {
                assertEquals(400, result.getResponse().getStatus());
                assertEquals("Insufficient funds: withdrawal needs 1000 öre, spendable is 0 öre",
                        JsonPath.read(result.getResponse().getContentAsString(), "$.detail"));
            }
        }
        assertEquals(0, account(accountId).cash());
    }

    // ---- Securities transfers in ------------------------------------------------

    @Test
    void transferInReturns201AndAddsTheShares() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();

        post("/accounts/" + accountId + "/transfers-in", """
                {"symbol": "%s", "quantity": 100, "cost": 5000, "externalReference": "%s"}
                """.formatted(symbol, reference()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.transactionId").isNumber());

        Position position = position(accountId, symbol);
        assertEquals(100, position.quantity());
        assertEquals(5_000, position.costBasis());
    }

    @Test
    void transferInOfUnknownInstrumentReturns400() throws Exception {
        long accountId = createCustomer();

        post("/accounts/" + accountId + "/transfers-in", """
                {"symbol": "NO-SUCH", "quantity": 100, "cost": 5000, "externalReference": "%s"}
                """.formatted(reference()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("No instrument with symbol NO-SUCH"));
    }

    // ---- Securities transfers out -----------------------------------------------

    @Test
    void transferOutReturns201AndMovesTheSharesToExternal() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();
        transferIn(accountId, symbol, 10, 100_000);

        MvcResult result = transferOut(accountId, symbol, 3, reference())
                .andExpect(status().isCreated())
                .andReturn();

        long transactionId = ((Number) JsonPath.read(result.getResponse().getContentAsString(),
                "$.transactionId")).longValue();
        assertEquals(List.of(-3L, 3L), ledgerAmounts(transactionId)); // customer, then EXTERNAL
        assertEquals(7, position(accountId, symbol).quantity());
    }

    @Test
    void transferOutLowersTheCostBasisByTheAverageCost() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();
        // 10 shares for 100 000 öre: 10 000 öre each, so 3 out leave 70 000.
        transferIn(accountId, symbol, 10, 100_000);

        transferOut(accountId, symbol, 3, reference()).andExpect(status().isCreated());

        assertEquals(70_000, position(accountId, symbol).costBasis());
    }

    @Test
    void transferOfEverythingLeavesAnEmptyPosition() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();
        transferIn(accountId, symbol, 10, 100_000);

        transferOut(accountId, symbol, 10, reference()).andExpect(status().isCreated());

        Position position = position(accountId, symbol);
        assertEquals(0, position.quantity());
        assertEquals(0, position.costBasis());
    }

    @Test
    void transferOutAboveSpendableReturns400AndChangesNothing() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();
        transferIn(accountId, symbol, 10, 100_000);

        transferOut(accountId, symbol, 15, reference())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail")
                        .value("Insufficient shares: transfer needs 15 " + symbol + ", spendable is 10"));

        assertEquals(10, position(accountId, symbol).quantity());
        assertEquals(100_000, position(accountId, symbol).costBasis());
    }

    @Test
    void sharesReservedByAnOpenSellCannotBeTransferredOut() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();
        transferIn(accountId, symbol, 10, 100_000);
        placeOrder(accountId, symbol, "SELL", "100", 10);

        transferOut(accountId, symbol, 1, reference())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail")
                        .value("Insufficient shares: transfer needs 1 " + symbol + ", spendable is 0"));

        assertEquals(10, position(accountId, symbol).quantity());
        assertEquals(10, position(accountId, symbol).reservedQuantity());
    }

    @Test
    void repeatedTransferOutReferenceReturns409AndMovesOnce() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();
        transferIn(accountId, symbol, 10, 100_000);
        String reference = reference();
        transferOut(accountId, symbol, 2, reference).andExpect(status().isCreated());

        transferOut(accountId, symbol, 2, reference)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Conflicts with existing data"));

        assertEquals(8, position(accountId, symbol).quantity());
    }

    @Test
    void transferOutQuantityOutsideTheLimitsReturns400() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();
        transferIn(accountId, symbol, 10, 100_000);

        transferOut(accountId, symbol, 0, reference())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Quantity must be positive, was 0"));
        transferOut(accountId, symbol, -5, reference())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Quantity must be positive, was -5"));
        transferOut(accountId, symbol, 1_000_000_001, reference())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Quantity must be at most 1000000000, was 1000000001"));

        assertEquals(10, position(accountId, symbol).quantity());
    }

    @Test
    void transferOutWithoutAPositionReturns400() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();

        transferOut(accountId, symbol, 1, reference())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Account " + accountId + " holds no " + symbol));
    }

    @Test
    void transferOutFromUnknownAccountReturns403() throws Exception {
        String symbol = createInstrument();

        transferOut(999_999, symbol, 1, reference())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Access denied"));
    }

    @Test
    void parallelTransfersOutOfAllSharesMoveThemOnce() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();
        transferIn(accountId, symbol, 10, 100_000);

        // Ten transfers at once, each of all 10 shares. Locked, the others wait and then
        // see 0 spendable; unlocked, they would all see 10 and fail on a CHECK instead.
        ExecutorService pool = Executors.newFixedThreadPool(10);
        List<MvcResult> results = new ArrayList<>();
        try {
            List<Callable<MvcResult>> calls = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                String reference = reference();
                calls.add(() -> transferOut(accountId, symbol, 10, reference).andReturn());
            }
            for (Future<MvcResult> future : pool.invokeAll(calls)) {
                results.add(future.get());
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, results.stream().filter(r -> r.getResponse().getStatus() == 201).count());
        for (MvcResult result : results) {
            if (result.getResponse().getStatus() != 201) {
                assertEquals(400, result.getResponse().getStatus());
                assertEquals("Insufficient shares: transfer needs 10 " + symbol + ", spendable is 0",
                        JsonPath.read(result.getResponse().getContentAsString(), "$.detail"));
            }
        }
        assertEquals(0, position(accountId, symbol).quantity());
    }

    // ---- Reading an account -----------------------------------------------------

    @Test
    void accountShowsCashReservationsAndPositions() throws Exception {
        long accountId = createCustomer();
        String symbol = createInstrument();
        post("/accounts/" + accountId + "/deposits", """
                {"amount": 100000, "externalReference": "%s"}
                """.formatted(reference())).andExpect(status().isCreated());
        post("/accounts/" + accountId + "/transfers-in", """
                {"symbol": "%s", "quantity": 10, "cost": 5000, "externalReference": "%s"}
                """.formatted(symbol, reference())).andExpect(status().isCreated());
        // A SELL of 4 at 100 and a BUY of 10 at 90: they do not cross, so both stay open.
        placeOrder(accountId, symbol, "SELL", "100", 4);
        placeOrder(accountId, symbol, "BUY", "90", 10);

        get("/accounts/" + accountId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(accountId))
                .andExpect(jsonPath("$.type").value("CUSTOMER"))
                .andExpect(jsonPath("$.label").value("Customer"))
                .andExpect(jsonPath("$.cash").value(100_000))
                .andExpect(jsonPath("$.reservedCash").value(900)) // 10 shares at 90 öre
                .andExpect(jsonPath("$.spendableCash").value(99_100))
                .andExpect(jsonPath("$.positions.length()").value(1))
                .andExpect(jsonPath("$.positions[0].symbol").value(symbol))
                .andExpect(jsonPath("$.positions[0].quantity").value(10))
                .andExpect(jsonPath("$.positions[0].reservedQuantity").value(4))
                .andExpect(jsonPath("$.positions[0].costBasis").value(5_000));
    }

    @Test
    void newAccountHasNoCashAndNoPositions() throws Exception {
        long accountId = createCustomer();

        get("/accounts/" + accountId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cash").value(0))
                .andExpect(jsonPath("$.positions").isEmpty());
    }

    @Test
    void readingUnknownAccountReturns403() throws Exception {
        get("/accounts/999999")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Access denied"));
    }

    // ---- Helpers ----------------------------------------------------------------

    private void deposit(long accountId, long amount) throws Exception {
        post("/accounts/" + accountId + "/deposits", """
                {"amount": %d, "externalReference": "%s"}
                """.formatted(amount, reference())).andExpect(status().isCreated());
    }

    private ResultActions withdraw(long accountId, long amount, String reference) throws Exception {
        return post("/accounts/" + accountId + "/withdrawals", """
                {"amount": %d, "externalReference": "%s"}
                """.formatted(amount, reference));
    }

    private void transferIn(long accountId, String symbol, long quantity, long cost) throws Exception {
        post("/accounts/" + accountId + "/transfers-in", """
                {"symbol": "%s", "quantity": %d, "cost": %d, "externalReference": "%s"}
                """.formatted(symbol, quantity, cost, reference())).andExpect(status().isCreated());
    }

    private ResultActions transferOut(long accountId, String symbol, long quantity, String reference)
            throws Exception {
        return post("/accounts/" + accountId + "/transfers-out", """
                {"symbol": "%s", "quantity": %d, "externalReference": "%s"}
                """.formatted(symbol, quantity, reference));
    }

    // The amounts of a ledger transaction's entries, in the order they were written.
    private List<Long> ledgerAmounts(long transactionId) throws SQLException {
        String sql = "SELECT amount FROM ledger_entries WHERE transaction_id = ? ORDER BY entry_id";
        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, transactionId);
            try (ResultSet rs = ps.executeQuery()) {
                List<Long> amounts = new ArrayList<>();
                while (rs.next()) {
                    amounts.add(rs.getLong("amount"));
                }
                return amounts;
            }
        }
    }

    private ResultActions get(String path) throws Exception {
        return mockMvc.perform(auth.withToken(MockMvcRequestBuilders.get(path), "GET", path));
    }

    private void placeOrder(long accountId, String symbol, String side, String price, long quantity)
            throws Exception {
        post("/accounts/" + accountId + "/orders", """
                {"clientOrderId": "%s", "symbol": "%s", "side": "%s", "orderType": "LIMIT",
                 "price": %s, "quantity": %d}
                """.formatted(reference(), symbol, side, price, quantity)).andExpect(status().isCreated());
    }

    private ResultActions post(String path, String json) throws Exception {
        return mockMvc.perform(auth.withToken(MockMvcRequestBuilders.post(path), "POST", path)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private long createCustomer() throws Exception {
        MvcResult result = post("/accounts", """
                {"type": "CUSTOMER", "label": "Customer"}
                """).andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.accountId")).longValue();
    }

    private String createInstrument() throws Exception {
        String symbol = "ACC-" + nextId++;
        post("/instruments", """
                {"symbol": "%s", "name": "Test instrument", "tickSize": 1, "lotSize": 1}
                """.formatted(symbol)).andExpect(status().isCreated());
        return symbol;
    }

    private static String reference() {
        return "api-test-" + nextId++;
    }

    private Account account(long accountId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return new AccountRepository().findById(conn, accountId).orElseThrow();
        }
    }

    private Position position(long accountId, String symbol) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return new PositionRepository().findByAccountIdAndSymbol(conn, accountId, symbol).orElseThrow();
        }
    }
}
