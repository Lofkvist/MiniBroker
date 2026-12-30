package se.lofkvist.minibroker.broker.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.jayway.jsonpath.JsonPath;

import se.lofkvist.minibroker.broker.TestcontainersConfiguration;
import se.lofkvist.minibroker.broker.domain.Account;
import se.lofkvist.minibroker.broker.domain.OrderRow;
import se.lofkvist.minibroker.broker.domain.Position;
import se.lofkvist.minibroker.broker.repository.AccountRepository;
import se.lofkvist.minibroker.broker.repository.OrderRepository;
import se.lofkvist.minibroker.broker.repository.PositionRepository;
import se.lofkvist.minibroker.engine.OrderStatus;

// Placing, cancelling, listing and reading orders through MockMvc. Shares the application context, and so
// the database and the matching engine, with the other API tests; each test uses its own
// accounts, instruments and client order ids, so no two tests meet in a book.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrderApiTest {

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

    // ---- Placing orders ---------------------------------------------------------

    @Test
    void limitBuyReturns201WithItsLocationAndReservesCash() throws Exception {
        long accountId = createCustomerWithCash(100_000);
        String symbol = createInstrument();

        MvcResult result = placeOrder(accountId, symbol, "BUY", "LIMIT", "100", 10)
                .andExpect(status().isCreated())
                .andReturn();

        long orderId = ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.orderId"))
                .longValue();
        assertEquals("/accounts/" + accountId + "/orders/" + orderId, result.getResponse().getHeader("Location"));
        OrderRow order = order(orderId);
        assertEquals(OrderStatus.NEW, order.status());
        assertNotNull(order.sequence());
        assertEquals(1_000, account(accountId).reservedCash()); // 10 shares at 100 öre
    }

    @Test
    void crossingOrdersTradeAndSettleBothAccounts() throws Exception {
        String symbol = createInstrument();
        long seller = createCustomer();
        transferIn(seller, symbol, 10);
        long buyer = createCustomerWithCash(100_000);

        long sellId = orderId(placeOrder(seller, symbol, "SELL", "LIMIT", "100", 10));
        long buyId = orderId(placeOrder(buyer, symbol, "BUY", "LIMIT", "100", 10));

        assertEquals(OrderStatus.FILLED, order(sellId).status());
        assertEquals(OrderStatus.FILLED, order(buyId).status());
        assertEquals(1_000, account(seller).cash());
        assertEquals(99_000, account(buyer).cash());
        assertEquals(10, position(buyer, symbol).quantity());
    }

    @Test
    void insufficientFundsReturns400() throws Exception {
        long accountId = createCustomerWithCash(500);
        String symbol = createInstrument();

        placeOrder(accountId, symbol, "BUY", "LIMIT", "100", 10)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail")
                        .value("Insufficient funds: order needs 1000 öre, spendable is 500 öre"));
    }

    @Test
    void unknownInstrumentReturns400() throws Exception {
        long accountId = createCustomerWithCash(100_000);

        placeOrder(accountId, "NO-SUCH", "BUY", "LIMIT", "100", 10)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("No instrument with symbol NO-SUCH"));
    }

    @Test
    void marketOrderWithPriceReturns400() throws Exception {
        long accountId = createCustomerWithCash(100_000);
        String symbol = createInstrument();

        placeOrder(accountId, symbol, "BUY", "MARKET", "100", 10)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("MARKET orders must not have a price, was 100"));
    }

    @Test
    void unknownSideReturns400() throws Exception {
        long accountId = createCustomerWithCash(100_000);
        String symbol = createInstrument();

        placeOrder(accountId, symbol, "HOLD", "LIMIT", "100", 10)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void missingSymbolReturns400() throws Exception {
        long accountId = createCustomerWithCash(100_000);

        post("/accounts/" + accountId + "/orders", """
                {"clientOrderId": "%s", "side": "BUY", "orderType": "LIMIT", "price": 100, "quantity": 10}
                """.formatted(clientOrderId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Symbol must not be null"));
    }

    @Test
    void repeatedClientOrderIdReturns409() throws Exception {
        long accountId = createCustomerWithCash(100_000);
        String symbol = createInstrument();
        String body = orderJson(symbol, "BUY", "LIMIT", "100", 10);
        post("/accounts/" + accountId + "/orders", body).andExpect(status().isCreated());

        post("/accounts/" + accountId + "/orders", body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Conflicts with existing data"));

        assertEquals(1_000, account(accountId).reservedCash()); // only the first order reserved
    }

    // ---- Cancelling orders ------------------------------------------------------

    @Test
    void cancelReturns204AndReleasesTheReservation() throws Exception {
        long accountId = createCustomerWithCash(100_000);
        String symbol = createInstrument();
        long orderId = orderId(placeOrder(accountId, symbol, "BUY", "LIMIT", "100", 10));

        delete("/accounts/" + accountId + "/orders/" + orderId)
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        assertEquals(OrderStatus.CANCELLED, order(orderId).status());
        assertEquals(0, account(accountId).reservedCash());
    }

    @Test
    void cancelOfAnotherAccountsOrderReturns400LikeAMissingOrder() throws Exception {
        long owner = createCustomerWithCash(100_000);
        long other = createCustomer();
        String symbol = createInstrument();
        long orderId = orderId(placeOrder(owner, symbol, "BUY", "LIMIT", "100", 10));

        delete("/accounts/" + other + "/orders/" + orderId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("No order with id " + orderId));

        assertEquals(OrderStatus.NEW, order(orderId).status());
    }

    @Test
    void cancelOfUnknownOrderReturns400() throws Exception {
        long accountId = createCustomer();

        delete("/accounts/" + accountId + "/orders/999999")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("No order with id 999999"));
    }

    @Test
    void secondCancelReturns400() throws Exception {
        long accountId = createCustomerWithCash(100_000);
        String symbol = createInstrument();
        long orderId = orderId(placeOrder(accountId, symbol, "BUY", "LIMIT", "100", 10));
        delete("/accounts/" + accountId + "/orders/" + orderId).andExpect(status().isNoContent());

        delete("/accounts/" + accountId + "/orders/" + orderId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(
                        "Only NEW or PARTIALLY_FILLED orders can be cancelled, order " + orderId + " is CANCELLED"));
    }

    // ---- Listing orders ---------------------------------------------------------

    @Test
    void ordersAreListedOldestFirstWithTheirState() throws Exception {
        long accountId = createCustomerWithCash(100_000);
        String symbol = createInstrument();
        long firstId = orderId(placeOrder(accountId, symbol, "BUY", "LIMIT", "100", 10));
        long secondId = orderId(placeOrder(accountId, symbol, "BUY", "LIMIT", "90", 5));
        delete("/accounts/" + accountId + "/orders/" + firstId).andExpect(status().isNoContent());

        get("/accounts/" + accountId + "/orders")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].orderId").value(firstId))
                .andExpect(jsonPath("$[0].status").value("CANCELLED"))
                .andExpect(jsonPath("$[1].orderId").value(secondId))
                .andExpect(jsonPath("$[1].symbol").value(symbol))
                .andExpect(jsonPath("$[1].side").value("BUY"))
                .andExpect(jsonPath("$[1].orderType").value("LIMIT"))
                .andExpect(jsonPath("$[1].price").value(90))
                .andExpect(jsonPath("$[1].quantity").value(5))
                .andExpect(jsonPath("$[1].remaining").value(5))
                .andExpect(jsonPath("$[1].status").value("NEW"))
                .andExpect(jsonPath("$[1].createdAt").isString())
                .andExpect(jsonPath("$[1].sequence").doesNotExist())
                .andExpect(jsonPath("$[1].accountId").doesNotExist());
    }

    @Test
    void filledOrderIsListedWithNothingRemaining() throws Exception {
        String symbol = createInstrument();
        long seller = createCustomer();
        transferIn(seller, symbol, 10);
        long buyer = createCustomerWithCash(100_000);
        orderId(placeOrder(seller, symbol, "SELL", "LIMIT", "100", 10));
        long buyId = orderId(placeOrder(buyer, symbol, "BUY", "LIMIT", "100", 4));

        get("/accounts/" + buyer + "/orders")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].orderId").value(buyId))
                .andExpect(jsonPath("$[0].status").value("FILLED"))
                .andExpect(jsonPath("$[0].remaining").value(0));
        get("/accounts/" + seller + "/orders")
                .andExpect(jsonPath("$[0].status").value("PARTIALLY_FILLED"))
                .andExpect(jsonPath("$[0].remaining").value(6));
    }

    @Test
    void accountWithoutOrdersListsNone() throws Exception {
        long accountId = createCustomer();

        get("/accounts/" + accountId + "/orders")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void listingOrdersOfUnknownAccountReturns403() throws Exception {
        get("/accounts/999999/orders")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Access denied"));
    }

    // ---- Reading one order ------------------------------------------------------

    @Test
    void locationOfPlacedOrderReturnsIt() throws Exception {
        long accountId = createCustomerWithCash(100_000);
        String symbol = createInstrument();
        MvcResult placed = placeOrder(accountId, symbol, "BUY", "LIMIT", "100", 10)
                .andExpect(status().isCreated())
                .andReturn();
        long orderId = ((Number) JsonPath.read(placed.getResponse().getContentAsString(), "$.orderId"))
                .longValue();

        get(placed.getResponse().getHeader("Location"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(orderId))
                .andExpect(jsonPath("$.symbol").value(symbol))
                .andExpect(jsonPath("$.side").value("BUY"))
                .andExpect(jsonPath("$.orderType").value("LIMIT"))
                .andExpect(jsonPath("$.price").value(100))
                .andExpect(jsonPath("$.quantity").value(10))
                .andExpect(jsonPath("$.remaining").value(10))
                .andExpect(jsonPath("$.status").value("NEW"))
                .andExpect(jsonPath("$.createdAt").isString())
                .andExpect(jsonPath("$.sequence").doesNotExist());
    }

    @Test
    void readingAnotherAccountsOrderReturns400LikeAMissingOrder() throws Exception {
        long owner = createCustomerWithCash(100_000);
        long other = createCustomer();
        String symbol = createInstrument();
        long orderId = orderId(placeOrder(owner, symbol, "BUY", "LIMIT", "100", 10));

        get("/accounts/" + other + "/orders/" + orderId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("No order with id " + orderId));
    }

    @Test
    void readingUnknownOrderReturns400() throws Exception {
        long accountId = createCustomer();

        get("/accounts/" + accountId + "/orders/999999")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("No order with id 999999"));
    }

    // ---- Helpers ----------------------------------------------------------------

    private ResultActions get(String path) throws Exception {
        return mockMvc.perform(auth.withToken(MockMvcRequestBuilders.get(path), "GET", path));
    }

    private ResultActions post(String path, String json) throws Exception {
        return mockMvc.perform(auth.withToken(MockMvcRequestBuilders.post(path), "POST", path)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions delete(String path) throws Exception {
        return mockMvc.perform(auth.withToken(MockMvcRequestBuilders.delete(path), "DELETE", path));
    }

    // price is the JSON text of the price, so "null" leaves it out.
    private String orderJson(String symbol, String side, String orderType, String price, long quantity) {
        return """
                {"clientOrderId": "%s", "symbol": "%s", "side": "%s", "orderType": "%s",
                 "price": %s, "quantity": %d}
                """.formatted(clientOrderId(), symbol, side, orderType, price, quantity);
    }

    private ResultActions placeOrder(long accountId, String symbol, String side, String orderType, String price,
            long quantity) throws Exception {
        return post("/accounts/" + accountId + "/orders", orderJson(symbol, side, orderType, price, quantity));
    }

    private long orderId(ResultActions placed) throws Exception {
        MvcResult result = placed.andExpect(status().isCreated()).andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.orderId")).longValue();
    }

    private long createCustomer() throws Exception {
        MvcResult result = post("/accounts", """
                {"type": "CUSTOMER", "label": "Customer"}
                """).andExpect(status().isCreated()).andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.accountId")).longValue();
    }

    private long createCustomerWithCash(long amount) throws Exception {
        long accountId = createCustomer();
        post("/accounts/" + accountId + "/deposits", """
                {"amount": %d, "externalReference": "%s"}
                """.formatted(amount, reference())).andExpect(status().isCreated());
        return accountId;
    }

    private void transferIn(long accountId, String symbol, long quantity) throws Exception {
        post("/accounts/" + accountId + "/transfers-in", """
                {"symbol": "%s", "quantity": %d, "cost": 0, "externalReference": "%s"}
                """.formatted(symbol, quantity, reference())).andExpect(status().isCreated());
    }

    private String createInstrument() throws Exception {
        String symbol = "ORD-" + nextId++;
        post("/instruments", """
                {"symbol": "%s", "name": "Test instrument", "tickSize": 1, "lotSize": 1}
                """.formatted(symbol)).andExpect(status().isCreated());
        return symbol;
    }

    private static String clientOrderId() {
        return "order-api-" + nextId++;
    }

    private static String reference() {
        return "order-api-ref-" + nextId++;
    }

    private Account account(long accountId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return new AccountRepository().findById(conn, accountId).orElseThrow();
        }
    }

    private OrderRow order(long orderId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return new OrderRepository().findById(conn, orderId).orElseThrow();
        }
    }

    private Position position(long accountId, String symbol) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return new PositionRepository().findByAccountIdAndSymbol(conn, accountId, symbol).orElseThrow();
        }
    }
}
