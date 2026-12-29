package com.bdp.server.security;

import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.exception.BdpException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** 授權只採主庫的已提交資料。角色繫結用環境主鍵，避免名稱重用繼承舊權限。 */
@Service
public class PermissionPolicy {
    private final JdbcTemplate db;
    private final EnvironmentContextResolver environments;
    private final SecurityActorContext actor;

    public PermissionPolicy(JdbcTemplate db, EnvironmentContextResolver environments, SecurityActorContext actor) {
        this.db = db;
        this.environments = environments;
        this.actor = actor;
    }

    /** 讀取政策版本。任何控制面副本均不快取舊權限。 */
    public long revision() {
        return db.queryForObject("select revision from bdp_rbac_meta where id=1", Long.class);
    }

    /** 全局管理權僅由 ALL 提供，不能在開發環境透過管理 API 擴權。 */
    static boolean global(String code) {
        return code.matches("(button:)?(admin:(user|audit|rbac|ai):.*|admin:environment:manage|features:ai:archive)");
    }

    /** 用一次聯結計算有效權限，停用任一層即不參與聯集。 */
    public Set<String> effective(long user, String scope) {
        var result = new TreeSet<String>();
        db.query("""
                select distinct p.code,b.env_scope from bdp_user u
                join bdp_user_role b on b.user_id=u.id
                join bdp_role r on r.code=b.role_code
                join bdp_role_permission rp on rp.role_code=r.code
                join bdp_permission p on rp.permission_code=p.code
                where u.id=? and u.status='ACTIVE' and r.enabled and p.enabled
                and b.env_scope in ('ALL',?)
                """, rs -> {
            String code = rs.getString(1);
            if ("ALL".equals(rs.getString(2)) || !global(code)) result.add(code);
        }, user, scope);
        return result;
    }

    /** 安全模式關閉時僅沿用既有本地開發身份，不允許外部傳入使用者識別。 */
    public Set<String> current(String scope) {
        var u = actor.user();
        if (u == UserService.DEV)
            return new TreeSet<>(db.queryForList("select code from bdp_permission where enabled", String.class));
        return u == null ? Set.of() : effective(u.id(), scope);
    }

    /** 與控制器共用環境解析器。缺少環境時唯讀使用唯一預設值。 */
    public long environment(HttpServletRequest request) {
        return environments.resolveForRead(request.getHeader(EnvironmentContextResolver.HEADER_NAME),
                request.getParameter(EnvironmentContextResolver.QUERY_PARAM_NAME)).environmentId();
    }

    boolean hasEnvironmentAccess() {
        return current("ALL").contains("admin:environment:view") ||
                db.queryForList("select id from bdp_environment", Long.class).stream().anyMatch(this::visible);
    }

    /** 清單與單筆查詢均須限制可見環境。 */
    public boolean visible(long id) {
        return current(Long.toString(id)).contains("admin:environment:view");
    }

    /** 呼叫端必須持有治理鎖。修改若移除最後一位有效全域超管或自己的管理權，拋例外回滾。 */
    void guard(boolean managedBefore) {
        int count = db.queryForObject("""
                select count(*) from bdp_user u join bdp_user_role b on b.user_id=u.id
                join bdp_role r on r.code=b.role_code
                join bdp_role_permission rp on rp.role_code=r.code
                join bdp_permission p on p.code=rp.permission_code
                where u.status='ACTIVE' and b.env_scope='ALL' and r.code='SUPER_ADMIN'
                and r.enabled and p.enabled and p.code='admin:rbac:manage'
                """, Integer.class);
        if (count < 1) throw new BdpException("LAST_ACTIVE_ADMIN", "請保留一名有效全局超級管理員", 409);
        if (managedBefore && !manages())
            throw new BdpException("SELF_LOCKOUT", "請先保留自己的全局管理權", 409);
        db.update("update bdp_rbac_meta set revision=revision+1 where id=1");
    }

    boolean manages() {
        return current("ALL").contains("admin:rbac:manage");
    }

    // 所有寫入先取得同一鎖，之後才能讀取管理員集合，避免兩個交易各自看到另一個管理員。
    long lock() {
        return db.queryForObject("select revision from bdp_rbac_meta where id=1 for update", Long.class);
    }

    void legacy(long id, String role) {
        String mapped = switch (role) {
            case "ADMIN" -> "SUPER_ADMIN";
            case "OPERATOR" -> "PLATFORM_OPS";
            case "VIEWER" -> "VIEWER";
            default -> throw new IllegalArgumentException("不支援的帳戶角色");
        };
        db.update("delete from bdp_user_role where user_id=?", id);
        db.update("insert into bdp_user_role(user_id,env_scope,role_code) values(?,'ALL',?)", id, mapped);
    }
}
