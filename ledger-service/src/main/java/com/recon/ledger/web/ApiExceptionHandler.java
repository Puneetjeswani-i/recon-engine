package com.recon.ledger.web;

import com.recon.ledger.domain.UnbalancedEntryException;
import com.recon.ledger.idempotency.IdempotencyKeyReusedException;
import com.recon.ledger.service.AccountNotFoundException;
import com.recon.ledger.service.CurrencyMismatchException;
import com.recon.ledger.service.EntryAlreadyReversedException;
import com.recon.ledger.service.EntryNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Turns domain errors into RFC 9457 "problem+json" responses:
 * {"type":..., "title":..., "status":422, "detail":"INR unbalanced by 1"}.
 *
 * <pre>
 *   400 Bad Request           malformed input (missing field, negative amount, bad currency code)
 *   404 Not Found             account or entry doesn't exist
 *   409 Conflict              the request clashes with current state (entry already reversed)
 *   422 Unprocessable Entity  well-formed, but breaks a ledger rule (unbalanced, wrong currency, overflow)
 *                             or reuses an Idempotency-Key with a different body
 * </pre>
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(UnbalancedEntryException.class)
    ProblemDetail unbalanced(UnbalancedEntryException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "Entry does not balance", e.getMessage());
    }

    @ExceptionHandler(CurrencyMismatchException.class)
    ProblemDetail currencyMismatch(CurrencyMismatchException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "Currency does not match account", e.getMessage());
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail keyReused(IdempotencyKeyReusedException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "Idempotency-Key reused", e.getMessage());
    }

    @ExceptionHandler(ArithmeticException.class)
    ProblemDetail overflow(ArithmeticException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "Amounts too large", "amounts overflow a 64-bit total");
    }

    @ExceptionHandler({AccountNotFoundException.class, EntryNotFoundException.class})
    ProblemDetail notFound(RuntimeException e) {
        return problem(HttpStatus.NOT_FOUND, "Not found", e.getMessage());
    }

    @ExceptionHandler(EntryAlreadyReversedException.class)
    ProblemDetail alreadyReversed(EntryAlreadyReversedException e) {
        return problem(HttpStatus.CONFLICT, "Entry already reversed", e.getMessage());
    }

    @ExceptionHandler({IllegalArgumentException.class, NullPointerException.class})
    ProblemDetail badRequest(RuntimeException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", e.getMessage());
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(status, detail);
        p.setTitle(title);
        return p;
    }
}
