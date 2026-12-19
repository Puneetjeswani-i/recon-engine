package com.recon.recon.classify;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Asks a local model (Ollama) for the cause. It reads only {@link Evidence#describe()}: facts code already
 * checked. Its answer is forced into the {@link Suggestion} JSON shape, so it can't reply with free text.
 */
@Component
public class AiClassifier implements BreakClassifier {

    /** ✍️ What the model is told about the job and what each category means. */
    static final String SYSTEM_PROMPT = """
            You are a reconciliation analyst at an Indian payment company. You get facts about ONE break: an item
            that did not match between our books and the bank's settlement statement. Code checked the facts and
            they are correct; do not recalculate amounts.

            Check the categories IN THIS ORDER and pick the FIRST one whose sign fully fits the facts:
            DUPLICATE, then MDR_DEDUCTION, then REFUND_PENDING, then TIMING, then UNKNOWN.

            - MDR_DEDUCTION: the bank reported its net amount, with its fee already taken off, as if it were the
              full amount. Sign: the same payment is on both sides and the bank's amount is lower by exactly the
              fee plus GST.
            - REFUND_PENDING: a refund we made that the bank has not processed yet. Sign: a REFUND in our books
              with nothing for it at the bank.
            - DUPLICATE: the bank sent the same line twice. Sign: a bank line that repeats one already matched.
            - TIMING: the bank will report it in a later file. Sign: posted AFTER the bank's daily cut-off, and
              the bank's file for the next day has NOT been imported yet. TIMING needs BOTH. If it was posted
              BEFORE the cut-off, or the next day's file HAS been imported, it is NOT TIMING.
            - UNKNOWN: none of these signs fit. Do not guess; UNKNOWN sends it to a person.

            confidence: a number from 0 to 1.
            explanation: one or two sentences naming the facts you used.
            """;

    private static final BeanOutputConverter<Suggestion> JSON = new BeanOutputConverter<>(Suggestion.class);

    private final ChatClient chat;
    private final String model;

    public AiClassifier(ChatClient.Builder chat, @Value("${recon.classifier.model:qwen2.5:3b}") String model) {
        this.chat = chat.build();
        this.model = model;
    }

    @Override
    public String name() {
        return model;
    }

    @Override
    public Suggestion classify(Evidence evidence) {
        Suggestion s = chat.prompt()
                .system(SYSTEM_PROMPT)
                .user(evidence.describe())
                .options(OllamaChatOptions.builder()
                        .model(model)
                        .temperature(0.0)                   // the same facts should get the same answer
                        .format(JSON.getJsonSchemaMap()))   // Ollama only produces JSON of this shape
                .call()
                .entity(Suggestion.class);
        return new Suggestion(s.category(), Math.clamp(s.confidence(), 0.0, 1.0), s.explanation());
    }
}
