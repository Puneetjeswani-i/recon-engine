package com.recon.recon.breaks;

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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * <pre>
 *   GET  /breaks?status=OPEN&kind=UNMATCHED_INTERNAL&assignee=me&limit=100
 *   GET  /breaks/{id}                    the break, its comments and its audit history
 *   POST /breaks/{id}/assign             {"assigneeId": 7}   (omit to take it yourself)
 *   POST /breaks/{id}/comments           {"body": "bank says it's in tomorrow's file"}
 * </pre>
 */
@RestController
@RequestMapping("/breaks")
public class BreakController {

    private final BreakService breaks;
    private final AuditLog audit;

    public BreakController(BreakService breaks, AuditLog audit) {
        this.breaks = breaks;
        this.audit = audit;
    }

    public record Detail(BreakService.Break breakItem, List<BreakService.Comment> comments, List<AuditLog.Entry> history) {
    }

    public record Assign(Long assigneeId) {
    }

    public record NewComment(String body) {
    }

    @GetMapping
    List<BreakService.Break> list(@RequestParam(required = false) String status, @RequestParam(required = false) String kind,
                                  @RequestParam(required = false) String assignee,
                                  @RequestParam(defaultValue = "100") int limit, @AuthenticationPrincipal Jwt jwt) {
        Long assigneeId = assignee == null ? null
                : assignee.equals("me") ? CurrentUser.of(jwt).id() : parseId(assignee);
        return breaks.list(status, kind, assigneeId, limit);
    }

    @GetMapping("/{id}")
    Detail get(@PathVariable long id) {
        return new Detail(breaks.get(id), breaks.comments(id), audit.history(BreakService.ENTITY, id));
    }

    @PostMapping("/{id}/assign")
    BreakService.Break assign(@PathVariable long id, @RequestBody(required = false) Assign body, @AuthenticationPrincipal Jwt jwt) {
        return breaks.assign(id, body == null ? null : body.assigneeId(), CurrentUser.of(jwt));
    }

    @PostMapping("/{id}/comments")
    ResponseEntity<BreakService.Comment> comment(@PathVariable long id, @RequestBody NewComment body, @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.status(HttpStatus.CREATED).body(breaks.comment(id, body == null ? null : body.body(), CurrentUser.of(jwt)));
    }

    private static long parseId(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("assignee must be 'me' or a user id");
        }
    }
}
