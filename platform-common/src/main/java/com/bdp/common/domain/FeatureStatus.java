package com.bdp.common.domain;

/**
 * Lifecycle status of a real-time feature stored in bdp_feature_meta.
 */
public enum FeatureStatus {
    PENDING_LOAD(0),
    ONLINE(1),
    FAILED(2),
    DISABLED(3);

    private final int code;

    FeatureStatus(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }

    public static FeatureStatus fromCode(int code) {
        for (FeatureStatus s : values()) {
            if (s.code == code) {
                return s;
            }
        }
        throw new IllegalArgumentException("Unknown FeatureStatus code: " + code);
    }
}
