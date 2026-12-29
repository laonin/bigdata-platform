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
    private final org.springframework.jdbc.core.JdbcTemplate db;
    public SecurityActorContext(@Value("${bdp.security.enabled:true}") boolean enabled, org.springframework.jdbc.core.JdbcTemplate db) {
        this.enabled = enabled;
        this.db = db;
    }

    /** 敏感腳本與作業覆寫必須依當前有效超管繫結判斷，舊會話的角色欄位可能已過時。 */
    @Override
    public boolean isAdmin() {
        if (!enabled) return true;
        var user = user();
        return user != null && db.queryForObject("""
            select count(*) from bdp_user_role b join bdp_role r on r.code=b.role_code
            join bdp_user u on u.id=b.user_id where b.user_id=? and b.env_scope='ALL'
            and b.role_code='SUPER_ADMIN' and r.enabled and u.status='ACTIVE'
            """, Integer.class, user.id()) > 0;
    }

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
