package com.signoff.engine.llm;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StopReason;

import java.util.List;
import java.util.stream.Collectors;

/**
 * LlmClient backed by the Anthropic Messages API through the official Java SDK.
 * Model and key come from the environment (LLM_MODEL, ANTHROPIC_API_KEY); nothing is hard-coded.
 */
public class AnthropicLlmClient implements LlmClient {

    private final AnthropicClient client;
    private final String model;
    private final long maxTokens;

    public AnthropicLlmClient(String apiKey, String model, long maxTokens) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("ANTHROPIC_API_KEY is not set");
        }
        this.client = AnthropicOkHttpClient.builder().apiKey(apiKey).build();
        this.model = model;
        this.maxTokens = maxTokens;
    }

    @Override
    public Completion complete(String system, List<Turn> conversation) {
        MessageCreateParams.Builder params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(maxTokens)
                .system(system);
        for (Turn turn : conversation) {
            if ("assistant".equals(turn.role())) {
                params.addAssistantMessage(turn.text());
            } else {
                params.addUserMessage(turn.text());
            }
        }

        long start = System.nanoTime();
        Message response = client.messages().create(params.build());
        long latency = (System.nanoTime() - start) / 1_000_000;

        // A refusal or a cut-off answer is not usable test JSON; say so instead of parsing half a document.
        response.stopReason().ifPresent(reason -> {
            if (reason.equals(StopReason.REFUSAL)) {
                throw new IllegalStateException("The model declined to answer this prompt");
            }
            if (reason.equals(StopReason.MAX_TOKENS)) {
                throw new IllegalStateException("The answer was cut off at max_tokens=" + maxTokens);
            }
        });

        String text = response.content().stream()
                .flatMap(block -> block.text().stream())
                .map(t -> t.text())
                .collect(Collectors.joining());
        return new Completion(text, response.usage().inputTokens(), response.usage().outputTokens(), latency, model);
    }

    @Override
    public String modelName() {
        return model;
    }
}
