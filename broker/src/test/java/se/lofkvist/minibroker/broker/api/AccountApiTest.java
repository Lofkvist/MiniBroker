package se.lofkvist.minibroker.broker.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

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

// POST /accounts, deposits and securities transfers in, through MockMvc. Shares the
// application context, and so the database, with the other API tests; each test uses
// its own accounts, symbols and external references.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AccountApiTest {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    DataSource dataSource;

    static long nextId = 1;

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
    void depositToUnknownAccountReturns400() throws Exception {
        post("/accounts/999999/deposits", """
                {"amount": 100000, "externalReference": "%s"}
                """.formatted(reference()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("No account with id 999999"));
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

    // ---- Helpers ----------------------------------------------------------------

    private ResultActions post(String path, String json) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.post(path).contentType(MediaType.APPLICATION_JSON).content(json));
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
            return new PositionRepository().findByAccountAndSymbol(conn, accountId, symbol).orElseThrow();
        }
    }
}
