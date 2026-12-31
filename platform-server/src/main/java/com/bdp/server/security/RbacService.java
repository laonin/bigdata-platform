package com.bdp.server.security;

import com.bdp.common.exception.BdpException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** 管理員編輯矩陣使用整份替換與政策世代，並行編輯不允許最後寫入者覆蓋他人。 */
@Service
public class RbacService {
    public record Assignment(String roleCode, String envScope) {}
    public record Grants(long revision, Set<Assignment> bindings) {}
    public record RoleEdit(long revision, boolean enabled, Set<String> permissions) {}
    public record PermissionEdit(long revision, Boolean enabled) {}
    record Role(String code, boolean enabled, boolean builtin, Set<String> permissions) {}
    record Permission(String code, String kind, String parentCode, boolean enabled) {
        /** 保留治理與環境入口，避免所有管理員都失去復原路徑。 */
        public boolean isProtectedResource() { return protectedCode(code); }
    }

    private static boolean protectedCode(String code) {
        return code.equals("menu:admin") || code.matches("(tab:|button:)?admin:(user|rbac|environment)(:.*)?");
    }
    record Binding(long userId, String envScope, String roleCode) {}
    record Matrix(long revision, List<Role> roles, List<Permission> permissions, List<Binding> bindings) {}

    private final JdbcTemplate db;
    private final PermissionPolicy policy;

    public RbacService(JdbcTemplate db, PermissionPolicy policy) {
        this.db = db;
        this.policy = policy;
    }

    /** 以一致快照讀取政策與顯示階層，避免每個角色各查一次。 */
    @Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Matrix matrix() {
        long revision = policy.revision();
        Map<String,Set<String>> permissions = new HashMap<>();
        db.query("select role_code,permission_code from bdp_role_permission", rs -> {
            permissions.computeIfAbsent(rs.getString(1), ignored -> new TreeSet<>()).add(rs.getString(2));
        });
        return new Matrix(revision,
            db.query("select code,enabled,builtin from bdp_role order by code", (r,i) ->
                new Role(r.getString(1),r.getBoolean(2),r.getBoolean(3),permissions.getOrDefault(r.getString(1),Set.of()))),
            db.query("select code,kind,parent_code,enabled from bdp_permission order by code", (r,i) ->
                new Permission(r.getString(1),r.getString(2),r.getString(3),r.getBoolean(4))),
            db.query("select user_id,env_scope,role_code from bdp_user_role order by user_id", (r,i) ->
                new Binding(r.getLong(1),r.getString(2),r.getString(3))));
    }

    // 僅記錄已驗證的角色、權限碼及環境識別，不序列化輸入 DTO。
    private void difference(Collection<String> before, Collection<String> after) {
        var add = new TreeSet<>(after);
        add.removeAll(before);
        var remove = new TreeSet<>(before);
        remove.removeAll(after);
        if (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes attributes) {
            attributes.getRequest().setAttribute("bdp.policy.diff","+" + add + " -" + remove);
        }
    }

    private void begin(long expected) {
        if (policy.lock() != expected) throw new BdpException("POLICY_CHANGED","權限已變更，請重新載入",409);
        if (!policy.manages()) throw new BdpException("FORBIDDEN","缺少管理權限",403);
    }

    private void validate(boolean valid) {
        if (!valid) throw new BdpException("INVALID_POLICY","請核對角色、環境與受保護權限",400);
    }

    /** 替換指定使用者的全部環境指派，非法環境或最後管理權被移除時全部回滾。 */
    @Transactional
    public void grant(long user, Grants grants) {
        begin(grants.revision());
        validate(grants.bindings()!=null && db.queryForObject("select count(*) from bdp_user where id=?",Integer.class,user)==1);
        var roles = db.queryForList("select code from bdp_role",String.class);
        var old = db.query("select role_code,env_scope from bdp_user_role where user_id=?",
                (rs,i) -> rs.getString(1)+"@"+rs.getString(2),user);
        db.update("delete from bdp_user_role where user_id=?", user);
        for (var b : grants.bindings()) {
            validate(b!=null && roles.contains(b.roleCode()) && b.envScope()!=null);
            if (!"ALL".equals(b.envScope())) {
                validate(!"SUPER_ADMIN".equals(b.roleCode()) && b.envScope().matches("[1-9][0-9]{0,17}"));
                validate(db.queryForList("select id from bdp_environment where id=? and status='ACTIVE' for update",
                        Long.class,Long.valueOf(b.envScope())).size()==1);
            }
            db.update("insert into bdp_user_role(user_id,env_scope,role_code) values(?,?,?)",user,b.envScope(),b.roleCode());
        }
        policy.guard(true);
        difference(old,grants.bindings().stream().map(b -> b.roleCode()+"@"+b.envScope()).toList());
    }

    /** 新增或修改角色。超管權限固定，授予父節點不會擴展成子權限。 */
    @Transactional
    public void save(String code, RoleEdit edit) {
        begin(edit.revision());
        validate(code.matches("[A-Z][A-Z0-9_]{1,63}") && !"SUPER_ADMIN".equals(code) && edit.permissions()!=null);
        var keys = db.queryForList("select code from bdp_permission",String.class);
        validate(keys.containsAll(edit.permissions()));
        difference(db.queryForList("select permission_code from bdp_role_permission where role_code=?",
                String.class,code),edit.permissions());
        if (db.queryForObject("select count(*) from bdp_role where code=?",Integer.class,code)==0)
            db.update("insert into bdp_role(code,enabled) values(?,?)",code,edit.enabled());
        else db.update("update bdp_role set enabled=? where code=?",edit.enabled(),code);
        db.update("delete from bdp_role_permission where role_code=?",code);
        for (String key : edit.permissions())
            db.update("insert into bdp_role_permission(role_code,permission_code) values(?,?)",code,key);
        policy.guard(true);
    }

    /** 全局開關只改定義，保留各角色的選取。以精確碼比對，避免定序規則接受不同大小寫。 */
    @Transactional
    public void permission(String code, PermissionEdit edit) {
        begin(edit.revision());
        validate(edit.enabled()!=null && !protectedCode(code));
        var old = db.query("select code,enabled from bdp_permission where code=?",
                (rs,i) -> Map.entry(rs.getString(1), rs.getBoolean(2)), code);
        validate(old.size()==1 && code.equals(old.get(0).getKey()));
        db.update("update bdp_permission set enabled=? where code=?",edit.enabled(),code);
        policy.guard(true);
        difference(List.of(code+"="+old.get(0).getValue()),List.of(code+"="+edit.enabled()));
    }

    /** 僅刪除自訂角色，連同繫結一次撤銷。 */
    @Transactional
    public void delete(String code,long revision) {
        begin(revision);
        validate(db.queryForObject("select count(*) from bdp_role where code=? and not builtin",Integer.class,code)==1);
        db.update("delete from bdp_user_role where role_code=?",code);
        db.update("delete from bdp_role_permission where role_code=?",code);
        db.update("delete from bdp_role where code=?",code);
        policy.guard(true);
    }
}
