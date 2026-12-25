package com.bdp.common.spi.script;

/**
 * Single AST security or template readability violation reported with exact line number.
 */
public class ScriptViolation {
    private String language;   // GROOVY | PYTHON
    private String ruleCode;   // e.g. SANDBOX_FORBIDDEN_CALL, TEMPLATE_MISSING_STAGE, PRECISION_DOUBLE_FORBIDDEN
    private int lineNumber;    // 1-based line number (0 if global)
    private String message;

    public ScriptViolation() {
    }

    public ScriptViolation(String language, String ruleCode, int lineNumber, String message) {
        this.language = language;
        this.ruleCode = ruleCode;
        this.lineNumber = lineNumber;
        this.message = message;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public String getRuleCode() {
        return ruleCode;
    }

    public void setRuleCode(String ruleCode) {
        this.ruleCode = ruleCode;
    }

    public int getLineNumber() {
        return lineNumber;
    }

    public void setLineNumber(int lineNumber) {
        this.lineNumber = lineNumber;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
