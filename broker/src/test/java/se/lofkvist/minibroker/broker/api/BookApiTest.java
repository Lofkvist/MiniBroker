package se.lofkvist.minibroker.broker.api;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

// GET /instruments/{symbol}/book through MockMvc. The book is the engine's, aggregated per
// price level: bids highest price first, asks lowest first, quantity the sum of what is
// still open at that price. Shares the application context with the other API tests;
// each test uses its own instrument, so it sees only its own orders.
//
// Most tests start from the same book (see restingBook):
//   bids  100 x 10 (two orders, 4 + 6)    asks  105 x 5 (two orders, 3 + 2)
//          95 x 1                               110 x 5
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class BookApiTest {

    @Autowired
    MockMvc mockMvc;

    static long nextId = 1;

    ApiAuth auth;

    @BeforeEach
    void logIn() {
        auth = new ApiAuth(mockMvc);
    }

    // ---- Reading the book -------------------------------------------------------

    @Test
    void newInstrumentHasAnEmptyBook() throws Exception {
        String symbol = createInstrument();

        get("/instruments/" + symbol + "/book")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.symbol").value(symbol))
                .andExpect(jsonPath("$.bids").isEmpty())
                .andExpect(jsonPath("$.asks").isEmpty());
    }

    @Test
    void restingOrdersAreSummedPerPriceLevelBestPriceFirst() throws Exception {
        Book book = restingBook();

        get("/instruments/" + book.symbol() + "/book")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bids.length()").value(2))
                .andExpect(jsonPath("$.bids[0].price").value(100))
                .andExpect(jsonPath("$.bids[0].quantity").value(10))
                .andExpect(jsonPath("$.bids[1].price").value(95))
                .andExpect(jsonPath("$.bids[1].quantity").value(1))
                .andExpect(jsonPath("$.asks.length()").value(2))
                .andExpect(jsonPath("$.asks[0].price").value(105))
                .andExpect(jsonPath("$.asks[0].quantity").value(5))
                .andExpect(jsonPath("$.asks[1].price").value(110))
                .andExpect(jsonPath("$.asks[1].quantity").value(5));
    }

    @Test
    void tradeReducesTheLevelItTookFrom() throws Exception {
        Book book = restingBook();
        long buyer = createCustomerWithCash(100_000);

        // Takes all 3 of the first order at 105 and 1 of the 2 behind it.
        placeOrder(buyer, book.symbol(), "BUY", "LIMIT", "105", 4).andExpect(status().isCreated());

        get("/instruments/" + book.symbol() + "/book")
                .andExpect(jsonPath("$.asks.length()").value(2))
                .andExpect(jsonPath("$.asks[0].price").value(105))
                .andExpect(jsonPath("$.asks[0].quantity").value(1))
                .andExpect(jsonPath("$.asks[1].price").value(110))
                .andExpect(jsonPath("$.bids[0].quantity").value(10));
    }

    @Test
    void levelDisappearsWhenItIsTakenCompletely() throws Exception {
        Book book = restingBook();
        long buyer = createCustomerWithCash(100_000);

        placeOrder(buyer, book.symbol(), "BUY", "LIMIT", "105", 5).andExpect(status().isCreated());

        get("/instruments/" + book.symbol() + "/book")
                .andExpect(jsonPath("$.asks.length()").value(1))
                .andExpect(jsonPath("$.asks[0].price").value(110))
                .andExpect(jsonPath("$.asks[0].quantity").value(5));
    }

    @Test
    void cancelledOrderLeavesTheBook() throws Exception {
        Book book = restingBook();

        delete("/accounts/" + book.buyer() + "/orders/" + book.bidAt95())
                .andExpect(status().isNoContent());

        get("/instruments/" + book.symbol() + "/book")
                .andExpect(jsonPath("$.bids.length()").value(1))
                .andExpect(jsonPath("$.bids[0].price").value(100))
                .andExpect(jsonPath("$.bids[0].quantity").value(10));
    }

    @Test
    void unfilledRestOfAMarketOrderDoesNotRest() throws Exception {
        Book book = restingBook();
        long buyer = createCustomerWithCash(100_000);

        // MARKET becomes IOC limited to the best ask plus 5%, 105 + 5 = 110: it takes all 10
        // asks, and the 2 left over are cancelled instead of resting as a bid.
        placeOrder(buyer, book.symbol(), "BUY", "MARKET", "null", 12).andExpect(status().isCreated());

        get("/instruments/" + book.symbol() + "/book")
                .andExpect(jsonPath("$.asks").isEmpty())
                .andExpect(jsonPath("$.bids.length()").value(2))
                .andExpect(jsonPath("$.bids[0].price").value(100))
                .andExpect(jsonPath("$.bids[0].quantity").value(10));
    }

    @Test
    void bookOfUnknownInstrumentReturns400() throws Exception {
        get("/instruments/NO-SUCH/book")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("No instrument with symbol NO-SUCH"));
    }

    // ---- Helpers ----------------------------------------------------------------

    record Book(String symbol, long buyer, long bidAt95) {
    }

    // The book drawn in the class comment, with one buying and one selling account.
    private Book restingBook() throws Exception {
        String symbol = createInstrument();
        long buyer = createCustomerWithCash(100_000);
        long seller = createCustomer();
        transferIn(seller, symbol, 10);

        placeOrder(buyer, symbol, "BUY", "LIMIT", "100", 4).andExpect(status().isCreated());
        placeOrder(buyer, symbol, "BUY", "LIMIT", "100", 6).andExpect(status().isCreated());
        long bidAt95 = orderId(placeOrder(buyer, symbol, "BUY", "LIMIT", "95", 1));
        placeOrder(seller, symbol, "SELL", "LIMIT", "105", 3).andExpect(status().isCreated());
        placeOrder(seller, symbol, "SELL", "LIMIT", "105", 2).andExpect(status().isCreated());
        placeOrder(seller, symbol, "SELL", "LIMIT", "110", 5).andExpect(status().isCreated());
        return new Book(symbol, buyer, bidAt95);
    }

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
    private ResultActions placeOrder(long accountId, String symbol, String side, String orderType, String price,
            long quantity) throws Exception {
        return post("/accounts/" + accountId + "/orders", """
                {"clientOrderId": "%s", "symbol": "%s", "side": "%s", "orderType": "%s",
                 "price": %s, "quantity": %d}
                """.formatted("book-api-" + nextId++, symbol, side, orderType, price, quantity));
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
                """.formatted(amount, "book-api-ref-" + nextId++)).andExpect(status().isCreated());
        return accountId;
    }

    private void transferIn(long accountId, String symbol, long quantity) throws Exception {
        post("/accounts/" + accountId + "/transfers-in", """
                {"symbol": "%s", "quantity": %d, "cost": 0, "externalReference": "%s"}
                """.formatted(symbol, quantity, "book-api-ref-" + nextId++)).andExpect(status().isCreated());
    }

    private String createInstrument() throws Exception {
        String symbol = "BOOK-" + nextId++;
        post("/instruments", """
                {"symbol": "%s", "name": "Test instrument", "tickSize": 1, "lotSize": 1}
                """.formatted(symbol)).andExpect(status().isCreated());
        return symbol;
    }
}
