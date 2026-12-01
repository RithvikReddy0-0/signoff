package com.signoff.engine.llm;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/** Picks the LLM provider from LLM_PROVIDER. Lazy, so the app starts without an API key. */
@Configuration
public class LlmConfig {

    @Bean
    @Lazy
    public LlmClient llmClient(@Value("${signoff.llm.provider}") String provider,
                               @Value("${signoff.llm.model}") String model,
                               @Value("${signoff.llm.max-tokens}") long maxTokens,
                               @Value("${ANTHROPIC_API_KEY:}") String apiKey) {
        return create(provider, model, maxTokens, apiKey);
    }

    public static LlmClient create(String provider, String model, long maxTokens, String apiKey) {
        return switch (provider.toLowerCase()) {
            case "anthropic" -> new AnthropicLlmClient(apiKey, model, maxTokens);
            case "oci" -> new OciGenAiLlmClient(model);
            default -> throw new IllegalArgumentException("Unknown LLM_PROVIDER " + provider);
        };
    }
}
