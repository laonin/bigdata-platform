package com.bdp.server.security;

import com.bdp.offline.OfflineAccess;
import com.bdp.common.exception.BdpException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/** 將既有 Session 與政策轉接至公共調度模組。 */
@Component
public class OfflineIdentity implements OfflineAccess {
    private final PermissionPolicy policy;
    private final SecurityActorContext actor;
    private final HttpServletRequest request;

    public OfflineIdentity(PermissionPolicy policy, SecurityActorContext actor, HttpServletRequest request) {
        this.policy=policy;
        this.actor=actor;
        this.request=request;
    }

    @Override
    public long environment() { return policy.environment(request); }

    @Override
    public String username() { return actor.currentUsername(); }

    @Override
    public void require(String code) {
        if (!policy.current(Long.toString(environment())).contains(code))
            throw new BdpException("FORBIDDEN","缺少操作權限",403);
    }
}
