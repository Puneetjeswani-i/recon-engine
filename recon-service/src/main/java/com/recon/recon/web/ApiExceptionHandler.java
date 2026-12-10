package com.recon.recon.web;

import com.recon.recon.settlement.DuplicateSettlementFileException;
import com.recon.recon.settlement.UnsupportedSettlementFileException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Errors as RFC 9457 problem+json, like ledger-service.
 * <pre>
 *   400  empty upload, bad run period
 *   404  no such settlement file or recon run
 *   409  this exact file was already imported
 *   422  not a format we can read (wrong header)
 * </pre>
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(DuplicateSettlementFileException.class)
    ProblemDetail duplicate(DuplicateSettlementFileException e) {
        return problem(HttpStatus.CONFLICT, "File already imported", e.getMessage());
    }

    @ExceptionHandler(UnsupportedSettlementFileException.class)
    ProblemDetail unsupported(UnsupportedSettlementFileException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "Unsupported file format", e.getMessage());
    }

    @ExceptionHandler(SettlementFileNotFoundException.class)
    ProblemDetail notFound(SettlementFileNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "Not found", e.getMessage());
    }

    @ExceptionHandler(com.recon.recon.adjustments.SelfApprovalException.class)
    ProblemDetail selfApproval(RuntimeException e) {
        return problem(HttpStatus.FORBIDDEN, "Four-eyes rule", e.getMessage());
    }

    @ExceptionHandler(com.recon.recon.adjustments.AdjustmentConflictException.class)
    ProblemDetail adjustmentConflict(RuntimeException e) {
        return problem(HttpStatus.CONFLICT, "Not possible in this state", e.getMessage());
    }

    @ExceptionHandler(com.recon.recon.adjustments.AdjustmentNotFoundException.class)
    ProblemDetail adjustmentNotFound(RuntimeException e) {
        return problem(HttpStatus.NOT_FOUND, "Not found", e.getMessage());
    }

    @ExceptionHandler(com.recon.recon.breaks.BreakNotFoundException.class)
    ProblemDetail breakNotFound(RuntimeException e) {
        return problem(HttpStatus.NOT_FOUND, "Not found", e.getMessage());
    }

    @ExceptionHandler(com.recon.recon.breaks.BreakConflictException.class)
    ProblemDetail breakConflict(RuntimeException e) {
        return problem(HttpStatus.CONFLICT, "Not possible in this state", e.getMessage());
    }

    @ExceptionHandler(ReconRunNotFoundException.class)
    ProblemDetail runNotFound(ReconRunNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "Not found", e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return problem(HttpStatus.BAD_REQUEST, "Bad request", e.getMessage());
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(status, detail);
        p.setTitle(title);
        return p;
    }
}
