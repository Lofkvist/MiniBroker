package se.lofkvist.minibroker.broker.api;

import java.io.IOException;
import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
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

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail rejected(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    // CHECK, NOT NULL, foreign key and unique constraints are part of the validation.
    @ExceptionHandler(SQLException.class)
    ProblemDetail database(SQLException e) {
        String state = e.getSQLState();
        if (UNIQUE_VIOLATION.equals(state)) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "Conflicts with existing data");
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

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail bug(IllegalStateException e) {
        log.error("Broken invariant", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error");
    }
}
