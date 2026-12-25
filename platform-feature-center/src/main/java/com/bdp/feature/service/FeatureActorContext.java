package com.bdp.feature.service;

/** Implemented by the security module when authenticated identities are enabled. */
public interface FeatureActorContext {
    String currentUsername();
    String currentRole();
    Long currentUserId();
    default boolean isAdmin() { return "ADMIN".equals(currentRole()); }
}
