package com.recon.recon.classify;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;

/**
 * The real model on the textbook breaks. Needs Ollama on localhost:11434 with the model pulled, so it only runs
 * when asked: {@code ./mvnw -pl recon-service test -Dtest=AiClassifierLiveTest -Dollama=true}
 */
@EnabledIfSystemProperty(named = "ollama", matches = "true")
class AiClassifierLiveTest {

    @Test
    void textbookBreaks() {
        var model = OllamaChatModel.builder().ollamaApi(OllamaApi.builder().build()).build();
        var ai = new AiClassifier(ChatClient.builder(model), System.getProperty("model", "qwen2.5:3b"));

        Map<Evidence, BreakCategory> expected = new LinkedHashMap<>();
        expected.put(Breaks.mdrOurSide(), BreakCategory.MDR_DEDUCTION);
        expected.put(Breaks.mdrBankSide(), BreakCategory.MDR_DEDUCTION);
        expected.put(Breaks.pendingRefund(), BreakCategory.REFUND_PENDING);
        expected.put(Breaks.duplicate(), BreakCategory.DUPLICATE);
        expected.put(Breaks.afterCutoff(), BreakCategory.TIMING);
        expected.put(Breaks.neverPaid(), BreakCategory.UNKNOWN);

        int right = 0;
        for (var e : expected.entrySet()) {
            long start = System.nanoTime();
            Suggestion s = ai.classify(e.getKey());
            boolean ok = s.category() == e.getValue();
            right += ok ? 1 : 0;
            System.out.printf("%s expected %-14s got %-14s %.2f %5.1fs  %s%n", ok ? "✓" : "✗", e.getValue(), s.category(),
                    s.confidence(), (System.nanoTime() - start) / 1e9, s.explanation());
        }
        System.out.printf("%d of %d right%n", right, expected.size());
        assertThat(right).isPositive();      // a smoke test; step 5 measures accuracy properly
    }
}
