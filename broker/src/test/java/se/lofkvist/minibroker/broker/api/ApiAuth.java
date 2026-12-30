package se.lofkvist.minibroker.broker.api;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.concurrent.atomic.AtomicLong;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.jayway.jsonpath.JsonPath;

import se.lofkvist.minibroker.broker.TestcontainersConfiguration;

// Logs in through the API, as a real client would: registers a customer and fetches
// bearer tokens. One per test instance; tokens are fetched on first use. Usernames are
// unique per call, so tests that share a database do not collide.
final class ApiAuth {

    private static final AtomicLong nextUser = new AtomicLong();

    private final MockMvc mockMvc;
    private String customerToken;
    private String operatorToken;

    ApiAuth(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    // The operator's token for creating instruments, the test's own customer's for the rest.
    MockHttpServletRequestBuilder withToken(MockHttpServletRequestBuilder request, String method, String path)
            throws Exception {
        boolean operator = method.equals("POST") && path.equals("/instruments");
        return bearer(request, operator ? operatorToken() : customerToken());
    }

    String customerToken() throws Exception {
        if (customerToken == null) {
            customerToken = newCustomerToken();
        }
        return customerToken;
    }

    String operatorToken() throws Exception {
        if (operatorToken == null) {
            operatorToken = login("operator", TestcontainersConfiguration.OPERATOR_PASSWORD);
        }
        return operatorToken;
    }

    // A token for a customer of its own, for tests that need a second user.
    String newCustomerToken() throws Exception {
        String username = "user-" + nextUser.incrementAndGet() + "-" + System.nanoTime() % 1_000_000_000;
        String password = "password-of-" + username;
        register(username, password).andExpect(status().isCreated());
        return login(username, password);
    }

    ResultActions register(String username, String password) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.post("/users")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"username": "%s", "password": "%s"}
                        """.formatted(username, password)));
    }

    ResultActions requestToken(String username, String password) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.post("/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"username": "%s", "password": "%s"}
                        """.formatted(username, password)));
    }

    String login(String username, String password) throws Exception {
        String body = requestToken(username, password)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.token");
    }

    static MockHttpServletRequestBuilder bearer(MockHttpServletRequestBuilder request, String token) {
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }
}
