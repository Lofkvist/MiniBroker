package se.lofkvist.minibroker.broker.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import se.lofkvist.minibroker.broker.TestcontainersConfiguration;

// POST /instruments through MockMvc: the full application, with requests handed to the
// controllers in memory instead of over a network socket. Shares the application context,
// and so the database, with the other API tests; each test uses a fresh symbol.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class InstrumentApiTest {

    @Autowired
    MockMvc mockMvc;

    static long nextId = 1;

    @Test
    void createdInstrumentReturns201WithItsLocation() throws Exception {
        String symbol = symbol();

        create(symbol, 1, 1)
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/instruments/" + symbol))
                .andExpect(jsonPath("$.symbol").value(symbol));
    }

    @Test
    void duplicateSymbolReturns409() throws Exception {
        String symbol = symbol();
        create(symbol, 1, 1).andExpect(status().isCreated());

        create(symbol, 1, 1)
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Conflicts with existing data"));
    }

    @Test
    void nonPositiveTickSizeReturns400WithTheReason() throws Exception {
        create(symbol(), 0, 1)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Tick size must be positive, was 0"));
    }

    @Test
    void malformedJsonReturns400() throws Exception {
        mockMvc.perform(post("/instruments").contentType(MediaType.APPLICATION_JSON).content("{\"symbol\": "))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
    }

    // ---- Helpers ----------------------------------------------------------------

    private static String symbol() {
        return "INST-" + nextId++;
    }

    private ResultActions create(String symbol, long tickSize, long lotSize) throws Exception {
        String body = """
                {"symbol": "%s", "name": "Test instrument", "tickSize": %d, "lotSize": %d}
                """.formatted(symbol, tickSize, lotSize);
        return mockMvc.perform(post("/instruments").contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
