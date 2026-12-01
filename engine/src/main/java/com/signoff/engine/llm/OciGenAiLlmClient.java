package com.signoff.engine.llm;

import java.util.List;

/**
 * TODO: not implemented. Placeholder for Oracle Cloud Infrastructure Generative AI,
 * so a client on OCI can keep prompts and data inside their tenancy.
 *
 * To implement: add the OCI Java SDK (generativeai-inference module), authenticate with
 * the instance principal or ~/.oci/config, call the chat endpoint with the system prompt
 * and turns below, and map the token usage into a Completion.
 * Select it with LLM_PROVIDER=oci.
 */
public class OciGenAiLlmClient implements LlmClient {

    private final String model;

    public OciGenAiLlmClient(String model) {
        this.model = model;
    }

    @Override
    public Completion complete(String system, List<Turn> conversation) {
        throw new UnsupportedOperationException(
                "TODO: OCI Generative AI client is not implemented yet. Use LLM_PROVIDER=anthropic.");
    }

    @Override
    public String modelName() {
        return model;
    }
}
