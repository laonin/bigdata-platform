package com.bdp.feature.ai.dto;

/**
 * Explicit explanation of a requested field, filter, or capability that is missing or unsupported
 * by approved platform metadata. Never silently ignored.
 */
public class UnsupportedConstraint {
    private String requestedConcept;
    private String missingFieldOrCapability;
    private String reason;

    public UnsupportedConstraint() {
    }

    public UnsupportedConstraint(String requestedConcept, String missingFieldOrCapability, String reason) {
        this.requestedConcept = requestedConcept;
        this.missingFieldOrCapability = missingFieldOrCapability;
        this.reason = reason;
    }

    public String getRequestedConcept() { return requestedConcept; }
    public void setRequestedConcept(String requestedConcept) { this.requestedConcept = requestedConcept; }
    public String getMissingFieldOrCapability() { return missingFieldOrCapability; }
    public void setMissingFieldOrCapability(String missingFieldOrCapability) { this.missingFieldOrCapability = missingFieldOrCapability; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
}
