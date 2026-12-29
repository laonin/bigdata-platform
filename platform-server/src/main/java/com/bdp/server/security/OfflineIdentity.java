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

    /** 讀取路由鑑權時使用的環境，禁止用任務內容指定另一個授權範圍。 */
    @Override
    public long environment() { return policy.environment(request); }

    /** 使用經驗證的請求身份記錄操作人。 */
    @Override
    public String username() { return actor.currentUsername(); }

    /** 額外的批量與腳本操作在服務層再次檢查，缺權即中斷整筆交易。 */
    @Override
    public void require(String code) {
        if (!policy.current(Long.toString(environment())).contains(code))
            throw new BdpException("FORBIDDEN","缺少操作權限",403);
    }
}
