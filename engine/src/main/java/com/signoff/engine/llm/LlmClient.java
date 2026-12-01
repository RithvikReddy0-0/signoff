package com.signoff.engine.llm;

import java.util.List;

/**
 * The only thing SignOff needs from a language model: send a conversation, get text back.
 * Keeping the interface this small means swapping providers (Anthropic, OCI Generative AI)
 * touches one class, and tests can use a fake.
 */
public interface LlmClient {

    /** One turn of the conversation; role is "user" or "assistant". */
    record Turn(String role, String text) {
        public static Turn user(String text) {
            return new Turn("user", text);
        }

        public static Turn assistant(String text) {
            return new Turn("assistant", text);
        }
    }

    record Completion(String text, long inputTokens, long outputTokens, long latencyMs, String model) {
    }

    Completion complete(String system, List<Turn> conversation);

    /** Model name stored with each generated test (test_cases.generated_by). */
    String modelName();
}
