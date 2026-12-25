package com.bdp.feature.dto;

import java.math.BigDecimal;

/**
 * Per-composite-key reconciliation comparison entry.
 */
public class FeatureVerifyItem {
    private String compositeKey;
    private BigDecimal onlineValue;
    private BigDecimal offlineExpectedValue;
    private BigDecimal baseVal;
    private BigDecimal rtDelta;
    private BigDecimal delta;
    private boolean passed;
    private String note;

    public String getCompositeKey() { return compositeKey; }
    public void setCompositeKey(String compositeKey) { this.compositeKey = compositeKey; }
    public BigDecimal getOnlineValue() { return onlineValue; }
    public void setOnlineValue(BigDecimal onlineValue) { this.onlineValue = onlineValue; }
    public BigDecimal getOfflineExpectedValue() { return offlineExpectedValue; }
    public void setOfflineExpectedValue(BigDecimal offlineExpectedValue) { this.offlineExpectedValue = offlineExpectedValue; }
    public BigDecimal getBaseVal() { return baseVal; }
    public void setBaseVal(BigDecimal baseVal) { this.baseVal = baseVal; }
    public BigDecimal getRtDelta() { return rtDelta; }
    public void setRtDelta(BigDecimal rtDelta) { this.rtDelta = rtDelta; }
    public BigDecimal getDelta() { return delta; }
    public void setDelta(BigDecimal delta) { this.delta = delta; }
    public boolean isPassed() { return passed; }
    public void setPassed(boolean passed) { this.passed = passed; }
    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }
}
