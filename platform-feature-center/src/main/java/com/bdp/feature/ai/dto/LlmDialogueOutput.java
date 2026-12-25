package com.bdp.feature.ai.dto;

import java.util.ArrayList;
import java.util.List;

/**
 * Deserialized structured JSON response returned by the local LLM under the versioned skill schema.
 */
public class LlmDialogueOutput {
    private String action; // PRODUCE_INTENT | CLARIFY | REJECT
    private String assistantReply;
    private List<String> clarificationQuestions = new ArrayList<>();
    private List<UnsupportedConstraint> unsupportedConstraints = new ArrayList<>();
    private StructuredFeatureIntent intent;

    public String getAction() { return action; }
    public void setAction(String action) { this.action = action; }
    public String getAssistantReply() { return assistantReply; }
    public void setAssistantReply(String assistantReply) { this.assistantReply = assistantReply; }
    public List<String> getClarificationQuestions() { return clarificationQuestions; }
    public void setClarificationQuestions(List<String> clarificationQuestions) {
        this.clarificationQuestions = clarificationQuestions == null ? new ArrayList<>() : clarificationQuestions;
    }
    public List<UnsupportedConstraint> getUnsupportedConstraints() { return unsupportedConstraints; }
    public void setUnsupportedConstraints(List<UnsupportedConstraint> unsupportedConstraints) {
        this.unsupportedConstraints = unsupportedConstraints == null ? new ArrayList<>() : unsupportedConstraints;
    }
    public StructuredFeatureIntent getIntent() { return intent; }
    public void setIntent(StructuredFeatureIntent intent) { this.intent = intent; }
}
