package com.bdp.server.security;

import com.bdp.feature.service.FeatureActorContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
@Primary
public class SecurityActorContext implements FeatureActorContext, com.bdp.jobops.service.ComputeJobService.RuntimeAccess {
    public boolean canOverrideArtifacts() { return isAdmin(); }
    private final boolean enabled;
    public SecurityActorContext(@Value("${bdp.security.enabled:true}") boolean enabled) { this.enabled = enabled; }

    public UserService.AuthUser user() {
        if (!enabled) return UserService.DEV;
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof UserService.AuthUser user
                ? user : null;
    }

    public String currentUsername() { var u = user(); return u == null ? "anonymous" : u.username(); }
    public String currentRole() { var u = user(); return u == null ? "ANONYMOUS" : u.role(); }
    // The H2 compatibility profile retains legacy cookie ownership.
    public Long currentUserId() { var u = user(); return u == null || !enabled ? null : u.id(); }
}
