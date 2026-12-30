package se.lofkvist.minibroker.broker.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import se.lofkvist.minibroker.broker.TestcontainersConfiguration;

// The generated API description and Swagger UI. Shares the application context with the
// other API tests and changes no data.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ApiDocsTest {

    @Autowired
    MockMvc mockMvc;

    @Test
    void apiDescriptionListsTheEndpoints() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("MiniBroker"))
                .andExpect(jsonPath("$.paths['/accounts/{accountId}/orders'].post").exists())
                .andExpect(jsonPath("$.paths['/accounts/{accountId}/transfers-out'].post").exists())
                .andExpect(jsonPath("$.paths['/instruments/{symbol}/book'].get").exists());
    }

    @Test
    void apiDescriptionDeclaresTheBearerToken() throws Exception {
        // What Swagger UI's Authorize button is built from.
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.securitySchemes.bearer.type").value("http"))
                .andExpect(jsonPath("$.components.securitySchemes.bearer.scheme").value("bearer"))
                .andExpect(jsonPath("$.security[0].bearer").exists());
    }

    @Test
    void swaggerUiPageIsServed() throws Exception {
        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk());
    }
}
