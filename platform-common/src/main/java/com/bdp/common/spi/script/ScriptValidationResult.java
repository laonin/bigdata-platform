package com.bdp.common.spi.script;

import java.util.ArrayList;
import java.util.List;

/**
 * Aggregated result of pre-flight AST security & readability template validation.
 */
public class ScriptValidationResult {
    private boolean valid;
    private List<ScriptViolation> violations = new ArrayList<>();

    public ScriptValidationResult() {
    }

    public ScriptValidationResult(boolean valid, List<ScriptViolation> violations) {
        this.valid = valid;
        this.violations = violations == null ? new ArrayList<>() : new ArrayList<>(violations);
    }

    public static ScriptValidationResult passed() {
        return new ScriptValidationResult(true, List.of());
    }

    public static ScriptValidationResult failed(List<ScriptViolation> violations) {
        return new ScriptValidationResult(false, violations);
    }

    public boolean isValid() {
        return valid;
    }

    public void setValid(boolean valid) {
        this.valid = valid;
    }

    public List<ScriptViolation> getViolations() {
        return violations;
    }

    public void setViolations(List<ScriptViolation> violations) {
        this.violations = violations == null ? new ArrayList<>() : new ArrayList<>(violations);
    }
}
