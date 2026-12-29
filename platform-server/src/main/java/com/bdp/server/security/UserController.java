package com.bdp.server.security;

import com.bdp.common.security.RequirePermission;

import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.api.ApiResponse;
import com.bdp.server.security.UserService.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {
    private final UserService users;
    private final EnvironmentContextResolver environments;

    public UserController(UserService users, EnvironmentContextResolver environments) {
        this.users = users;
        this.environments = environments;
    }

    @RequirePermission("admin:user:view")
    @GetMapping
    public ApiResponse<List<UserItem>> list() { return ApiResponse.ok(users.list()); }

    @RequirePermission("admin:user:manage")
    @PostMapping
    public ApiResponse<UserItem> create(@RequestBody UserCreateRequest body,
            @RequestHeader(value = "X-BDP-Environment", required = false) String env) {
        environments.resolveForMutation(env, null);
        return ApiResponse.ok(users.create(body));
    }

    @RequirePermission("admin:user:manage")
    @PutMapping("/{id}")
    public ApiResponse<UserItem> update(@PathVariable Long id, @RequestBody UserUpdateRequest body,
            HttpServletRequest request,
            @RequestHeader(value = "X-BDP-Environment", required = false) String env) {
        environments.resolveForMutation(env, null);
        var result = users.update(id, body);
        if (result.disabledNow()) request.setAttribute(AuditFilter.USER_DISABLED, true);
        return ApiResponse.ok(result.user());
    }
}
