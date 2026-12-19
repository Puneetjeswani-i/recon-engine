package com.recon.recon.classify;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * <pre>
 *   GET /breaks/{id}/suggestion?by=ai      the model's guess at the cause (slow: seconds on CPU)
 *   GET /breaks/{id}/suggestion?by=rules   the rules' answer (instant)
 * </pre>
 * Only a suggestion: nothing is saved and nothing changes. A person still decides and proposes the adjustment.
 */
@RestController
public class SuggestionController {

    private final EvidenceBuilder evidence;
    private final RulesClassifier rules;
    private final AiClassifier ai;

    public SuggestionController(EvidenceBuilder evidence, RulesClassifier rules, AiClassifier ai) {
        this.evidence = evidence;
        this.rules = rules;
        this.ai = ai;
    }

    /** what the classifier said, by whom, and the facts it was given (so a person can check its reasoning) */
    public record Answer(String by, BreakCategory category, double confidence, String explanation, String facts) {
    }

    @GetMapping("/breaks/{id}/suggestion")
    Answer suggest(@PathVariable long id, @RequestParam(defaultValue = "ai") String by) {
        BreakClassifier classifier = switch (by) {
            case "ai" -> ai;
            case "rules" -> rules;
            default -> throw new IllegalArgumentException("by must be 'ai' or 'rules'");
        };
        Evidence e = evidence.forBreak(id);         // unknown break → 404 before we ask anyone
        Suggestion s;
        try {
            s = classifier.classify(e);
        } catch (RuntimeException failed) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    classifier.name() + " did not answer; try by=rules", failed);
        }
        return new Answer(classifier.name(), s.category(), s.confidence(), s.explanation(), e.describe());
    }
}
