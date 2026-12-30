package se.lofkvist.minibroker.broker.security;

import java.io.IOException;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

// Requests refused by the security filters never reach ApiExceptionHandler, so they get
// their problem details (RFC 9457) here, with fixed texts: why a token failed is not
// told to the client.
class ProblemResponses implements AuthenticationEntryPoint, AccessDeniedHandler {

    // No token, or one that is malformed, forged or expired.
    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException e) throws IOException {
        // RFC 6750: a 401 names the scheme the client should use.
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        write(response, HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized", "A valid bearer token is required");
    }

    // A valid token, but the wrong role or someone else's account.
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
            AccessDeniedException e) throws IOException {
        write(response, HttpServletResponse.SC_FORBIDDEN, "Forbidden", "Access denied");
    }

    // The texts are constants without quotes or backslashes, so no JSON escaping is needed.
    private static void write(HttpServletResponse response, int status, String title, String detail)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + title + "\",\"status\":" + status
                + ",\"detail\":\"" + detail + "\"}");
    }
}
