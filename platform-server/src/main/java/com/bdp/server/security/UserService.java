package com.bdp.server.security;

import com.bdp.common.exception.BdpException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;

@Service
public class UserService implements SmartInitializingSingleton {
    public record AuthUser(Long id, String username, String displayName, String role, String status,
                           boolean authEnabled) implements Serializable {}
    public record UserItem(Long id, String username, String displayName, String role, String status,
                           Instant lastLoginAt, Instant createdAt, Instant updatedAt) {}
    public record UserUpdateResult(UserItem user, boolean disabledNow) {}
    public record UserCreateRequest(String username, String displayName, String password, String role, String status) {
        @Override public String toString() { return "UserCreateRequest[redacted]"; }
    }
    public record UserUpdateRequest(String displayName, String password, String role, String status) {
        @Override public String toString() { return "UserUpdateRequest[redacted]"; }
    }
    static final AuthUser DEV = new AuthUser(0L, "dev-admin", "Dev Admin", "ADMIN", "ACTIVE", false);
    record Login(AuthUser user, long epoch) {}

    private final BdpUserRepository users;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final String dummyHash = encoder.encode(java.util.UUID.randomUUID().toString());
    @Value("${bdp.security.enabled:true}") private boolean enabled;
    @Value("${bdp.security.dev-mode:false}") private boolean devMode;
    @Value("${bdp.security.admin.username:${BDP_ADMIN_USERNAME:admin}}") private String initialUsername;
    @Value("${bdp.security.admin.password:${BDP_ADMIN_PASSWORD:}}") private String initialPassword;

    private final PermissionPolicy policy;

    public UserService(BdpUserRepository users, PermissionPolicy policy) {
        this.users = users;
        this.policy = policy;
    }

    @Override
    @Transactional
    public void afterSingletonsInstantiated() {
        try {
            if (!enabled || users.count() != 0) return;
            if (initialPassword.isBlank() && !devMode)
                throw new IllegalStateException("BDP_ADMIN_PASSWORD is required to initialize the first administrator");
            insert(new UserCreateRequest(initialUsername, "Administrator",
                    initialPassword.isBlank() ? "admin" : initialPassword, "ADMIN", "ACTIVE"));
        } finally {
            initialPassword = null;
        }
    }

    @Transactional
    public Login authenticate(String username, String password) {
        var u = users.findByUsername(username == null ? "" : username.trim()).orElse(null);
        if (!validPassword(password) || !encoder.matches(password, u == null ? dummyHash : u.passwordHash)
                || u == null || !"ACTIVE".equals(u.status)) throw new BadCredentialsException("Invalid credentials");
        u.lastLoginAt = u.updatedAt = Instant.now();
        return new Login(authUser(u), u.sessionEpoch);
    }

    AuthUser validate(Long id, long epoch, String role) {
        return users.activeSession(id, epoch, role)
                .map(u -> new AuthUser(u.getId(), u.getUsername(), u.getDisplayName(), u.getRole(), u.getStatus(), true))
                .orElse(null);
    }

    private static AuthUser authUser(BdpUserEntity u) {
        return new AuthUser(u.id, u.username, u.displayName, u.role, u.status, true);
    }

    private static UserItem item(BdpUserEntity u) {
        return new UserItem(u.id, u.username, u.displayName, u.role, u.status, u.lastLoginAt, u.createdAt, u.updatedAt);
    }

    public List<UserItem> list() {
        return users.findAll(org.springframework.data.domain.Sort.by("id")).stream().map(UserService::item).toList();
    }

    /** 舊介面建帳會附帶全域角色，因此與直接指派角色使用相同治理權限。 */
    @Transactional
    public UserItem create(UserCreateRequest body) {
        policy.lock();
        if (!policy.manages()) throw new BdpException("FORBIDDEN","建立角色繫結需要管理權限",403);
        return insert(body);
    }

    private UserItem insert(UserCreateRequest body) {
        policy.lock();
        var u = new BdpUserEntity();
        u.username = body.username() == null ? "" : body.username().trim();
        if (!u.username.matches("[A-Za-z0-9._@+-]{1,64}")) throw invalid();
        if (users.existsByUsername(u.username)) throw new BdpException("USERNAME_EXISTS", "Username already in use", 409);
        u.displayName = body.displayName();
        u.role = body.role();
        u.status = body.status() == null ? "ACTIVE" : body.status();
        validateFields(u);
        u.passwordHash = hash(body.password());
        users.saveAndFlush(u);
        policy.legacy(u.id, u.role);
        policy.guard(false);
        return item(u);
    }

    /** 變更身份、密碼或有效狀態時同步失效會話，僅允許一般帳戶管理員修改顯示名稱。 */
    @Transactional
    public UserUpdateResult update(Long id, UserUpdateRequest body) {
        // 先鎖政策再鎖帳戶。與角色分配採相同順序，避免併發降級繞過最後管理員保護。
        policy.lock();
        boolean managed = policy.manages();
        var locked = users.lockTargetAndAdministrators(id);
        var u = locked.stream().filter(row -> row.id.equals(id)).findFirst()
                .orElseThrow(() -> new BdpException("USER_NOT_FOUND", "User not found", 404));
        String role = u.role, status = u.status;
        if (body.displayName() != null) u.displayName = body.displayName();
        if (body.role() != null) u.role = body.role();
        if (body.status() != null) u.status = body.status();
        validateFields(u);
        if (!managed && (!role.equals(u.role) || !status.equals(u.status) || body.password() != null))
            throw new BdpException("FORBIDDEN","敏感帳戶變更需要管理權限",403);
        if (body.password() != null) u.passwordHash = hash(body.password());
        if (!role.equals(u.role) || !status.equals(u.status) || body.password() != null) u.sessionEpoch++;
        u.updatedAt = Instant.now();
        users.flush();
        if (!role.equals(u.role)) policy.legacy(u.id, u.role);
        policy.guard(managed);
        return new UserUpdateResult(item(u), "ACTIVE".equals(status) && "DISABLED".equals(u.status));
    }

    private static void validateFields(BdpUserEntity u) {
        if (u.displayName == null || u.displayName.isBlank() || u.displayName.length() > 128
                || u.role == null || !Set.of("ADMIN", "OPERATOR", "VIEWER").contains(u.role)
                || !Set.of("ACTIVE", "DISABLED").contains(u.status)) throw invalid();
    }

    private static boolean validPassword(String value) {
        return value != null && !value.isBlank() && value.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    private String hash(String value) {
        if (!validPassword(value)) throw invalid();
        return encoder.encode(value);
    }

    private static BdpException invalid() {
        return new BdpException("INVALID_USER", "Invalid account fields or password", 400);
    }
}
