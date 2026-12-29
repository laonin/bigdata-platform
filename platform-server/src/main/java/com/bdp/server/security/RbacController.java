package com.bdp.server.security;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.security.RequirePermission;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import java.util.*;

/** 授權管理入口。寫入均要求權限世代，整體治理只接受全域權限。 */
@RestController
@RequestMapping("/api/v1/rbac")
public class RbacController {
    private final RbacService service;
    private final PermissionPolicy policy;
    private final JdbcTemplate db;

    public RbacController(RbacService service, PermissionPolicy policy, JdbcTemplate db) {
        this.service = service;
        this.policy = policy;
        this.db = db;
    }

    @GetMapping
    @RequirePermission("admin:rbac:view")
    ApiResponse<?> matrix() { return ApiResponse.ok(service.matrix()); }

    @GetMapping("/users/{id}")
    @RequirePermission("admin:rbac:view")
    ApiResponse<?> preview(@PathVariable long id, @RequestParam String scope) {
        return ApiResponse.ok(policy.effective(id, scope));
    }

    @PutMapping("/users/{id}")
    @RequirePermission("admin:rbac:manage")
    ApiResponse<?> grant(@PathVariable long id, @RequestBody RbacService.Grants body) {
        service.grant(id,body);
        return ApiResponse.ok(policy.revision());
    }

    @PutMapping("/roles/{code}")
    @RequirePermission("admin:rbac:manage")
    ApiResponse<?> save(@PathVariable String code, @RequestBody RbacService.RoleEdit body) {
        service.save(code,body);
        return ApiResponse.ok(policy.revision());
    }

    @PutMapping("/permissions/{code}")
    @RequirePermission("admin:rbac:manage")
    ApiResponse<?> permission(@PathVariable String code, @RequestBody RbacService.PermissionEdit body) {
        service.permission(code,body);
        return ApiResponse.ok(policy.revision());
    }

    @DeleteMapping("/roles/{code}")
    @RequirePermission("admin:rbac:manage")
    ApiResponse<?> delete(@PathVariable String code,@RequestParam long revision) {
        service.delete(code,revision);
        return ApiResponse.ok(policy.revision());
    }

    record Event(String actor, String action, String detail, String outcome, java.time.Instant createdAt) {}

    @GetMapping("/audit")
    @RequirePermission("admin:audit:view")
    ApiResponse<?> audit() {
        return ApiResponse.ok(db.query("""
            select actor_username,action,detail_message,outcome,created_at from bdp_audit_log
            where resource_type in ('RBAC','USER') order by id desc limit 100
            """, (rs,i) -> new Event(rs.getString(1),rs.getString(2),rs.getString(3),
                    rs.getString(4),rs.getTimestamp(5).toInstant())));
    }
}
