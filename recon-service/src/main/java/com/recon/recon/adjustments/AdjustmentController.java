package com.recon.recon.adjustments;

import com.recon.recon.audit.AuditLog;
import com.recon.recon.security.CurrentUser;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * <pre>
 *   POST /breaks/{id}/adjustments      maker    {"reason": "bank confirmed it will never pay"}
 *   POST /adjustments/{id}/approve     checker  {"note": "ok"}       → posts to the ledger
 *   POST /adjustments/{id}/reject      checker  {"note": "wrong break, check the late file"}
 *   GET  /adjustments?status=PROPOSED  anyone   the checker's queue
 *   GET  /adjustments/{id}             anyone   with its audit history
 * </pre>
 */
@RestController
public class AdjustmentController {

    private final AdjustmentService adjustments;
    private final AdjustmentPoster poster;
    private final AuditLog audit;

    public AdjustmentController(AdjustmentService adjustments, AdjustmentPoster poster, AuditLog audit) {
        this.adjustments = adjustments;
        this.poster = poster;
        this.audit = audit;
    }

    public record Proposal(String reason) {
    }

    public record Decision(String note) {
    }

    public record Detail(Adjustment adjustment, List<AuditLog.Entry> history) {
    }

    @PostMapping("/breaks/{breakId}/adjustments")
    ResponseEntity<Adjustment> propose(@PathVariable long breakId, @RequestBody Proposal body, @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(adjustments.propose(breakId, body == null ? null : body.reason(), CurrentUser.of(jwt)));
    }

    @PostMapping("/adjustments/{id}/approve")
    Adjustment approve(@PathVariable long id, @RequestBody(required = false) Decision body, @AuthenticationPrincipal Jwt jwt) {
        adjustments.approve(id, body == null ? null : body.note(), CurrentUser.of(jwt));
        poster.post(id);                     // after the approval committed; if the ledger is down it stays APPROVED
        return adjustments.get(id);
    }

    @PostMapping("/adjustments/{id}/reject")
    Adjustment reject(@PathVariable long id, @RequestBody(required = false) Decision body, @AuthenticationPrincipal Jwt jwt) {
        return adjustments.reject(id, body == null ? null : body.note(), CurrentUser.of(jwt));
    }

    @GetMapping("/adjustments")
    List<Adjustment> list(@RequestParam(required = false) String status, @RequestParam(required = false) Long breakId,
                          @RequestParam(defaultValue = "100") int limit) {
        return adjustments.list(status, breakId, limit);
    }

    @GetMapping("/adjustments/{id}")
    Detail get(@PathVariable long id) {
        return new Detail(adjustments.get(id), audit.history(AdjustmentService.ENTITY, id));
    }
}
