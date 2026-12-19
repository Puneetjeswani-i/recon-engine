package com.recon.recon.classify;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

/** Against a fake model that answers with canned JSON: what we send, and how the answer is read. No Ollama needed. */
class AiClassifierTest {

    /** Answers every prompt with {@code json} and remembers the prompts. */
    static class FakeModel implements ChatModel {
        final String json;
        final List<Prompt> prompts = new ArrayList<>();

        FakeModel(String json) {
            this.json = json;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            return new ChatResponse(List.of(new Generation(new AssistantMessage(json))));
        }
    }

    AiClassifier classifierAnswering(FakeModel model) {
        return new AiClassifier(ChatClient.builder(model), "test-model");
    }

    @Test
    void sendsTheJobAndTheFactsAndReadsTheJsonAnswer() {
        var model = new FakeModel("""
                {"category": "MDR_DEDUCTION", "confidence": 0.9, "explanation": "Short by exactly fee plus GST."}""");

        Suggestion s = classifierAnswering(model).classify(Breaks.mdrOurSide());

        assertThat(s).isEqualTo(new Suggestion(BreakCategory.MDR_DEDUCTION, 0.9, "Short by exactly fee plus GST."));
        var messages = model.prompts.getFirst().getInstructions();
        assertThat(messages.getFirst().getMessageType()).isEqualTo(MessageType.SYSTEM);
        assertThat(messages.getFirst().getText()).contains("MDR_DEDUCTION", "REFUND_PENDING", "DUPLICATE", "TIMING", "UNKNOWN");
        assertThat(messages.getLast().getMessageType()).isEqualTo(MessageType.USER);
        assertThat(messages.getLast().getText()).contains(Breaks.mdrOurSide().describe());
    }

    @Test
    void aConfidenceOutsideZeroToOneIsClamped() {
        var model = new FakeModel("""
                {"category": "TIMING", "confidence": 7, "explanation": "Very sure."}""");

        assertThat(classifierAnswering(model).classify(Breaks.afterCutoff()).confidence()).isEqualTo(1.0);
    }

    @Test
    void theSystemPromptGivesEveryCategoryASign() {
        for (BreakCategory c : BreakCategory.values()) {
            assertThat(AiClassifier.SYSTEM_PROMPT).contains("- " + c.name() + ":");
        }
        assertThat(AiClassifier.SYSTEM_PROMPT).doesNotContain("____");
    }
}
