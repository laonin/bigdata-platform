package com.bdp.common.domain;

/**
 * Unified changelog semantics emitted by EventFormatParser plugins (e.g. CanalJsonFormatParser).
 */
public enum ChangeKind {
    INSERT("+I"),
    UPDATE_BEFORE("-U"),
    UPDATE_AFTER("+U"),
    DELETE("-D");

    private final String symbol;

    ChangeKind(String symbol) {
        this.symbol = symbol;
    }

    public String getSymbol() {
        return symbol;
    }

    public boolean isRetract() {
        return this == UPDATE_BEFORE || this == DELETE;
    }
}
