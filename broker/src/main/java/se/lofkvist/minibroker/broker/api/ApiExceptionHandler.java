package se.lofkvist.minibroker.broker.api;

import java.io.IOException;
import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// Turns the broker's exceptions into HTTP responses, as RFC 9457 problem details
// (application/problem+json). Only IllegalArgumentException messages reach the client;
// the others can contain internals, so the client gets a fixed text and the log the rest.
@RestControllerAdvice
class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    // SQLState classes and codes, see the PostgreSQL error codes appendix.
    private static final String INTEGRITY_CONSTRAINT_VIOLATION = "23";
    private static final String UNIQUE_VIOLATION = "23505";
    private static final String NUMERIC_VALUE_OUT_OF_RANGE = "22003";

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail rejected(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    // A failed login. The same text for a wrong password and an unknown username.
    @ExceptionHandler(BadCredentialsException.class)
    ProblemDetail badCredentials(BadCredentialsException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Invalid username or password");
    }

    // CHECK, NOT NULL, foreign key and unique constraints are part of the validation.
    @ExceptionHandler(SQLException.class)
    ProblemDetail database(SQLException e) {
        String state = e.getSQLState();
        if (UNIQUE_VIOLATION.equals(state)) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "Conflicts with existing data");
        }
        // A sum outgrew BIGINT; the request limits make this unlikely, but it is the
        // request that would push the value out of range, not a broken invariant.
        if (NUMERIC_VALUE_OUT_OF_RANGE.equals(state)) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "A value is out of range");
        }
        if (state != null && state.startsWith(INTEGRITY_CONSTRAINT_VIOLATION)) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Rejected by a database rule");
        }
        log.error("Database error", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error");
    }

    // A failed journal append stops the sequencer; trading resumes after a restart.
    @ExceptionHandler(IOException.class)
    ProblemDetail journal(IOException e) {
        log.error("Journal write failed", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Trading is unavailable");
    }

    // ArithmeticException is an overflow the request limits should have prevented.
    @ExceptionHandler({ IllegalStateException.class, ArithmeticException.class })
    ProblemDetail bug(RuntimeException e) {
        log.error("Broken invariant", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error");
    }
}
