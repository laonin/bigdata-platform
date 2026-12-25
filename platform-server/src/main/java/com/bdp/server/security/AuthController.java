package com.bdp.server.security;

import com.bdp.common.api.ApiResponse;
import com.bdp.server.security.UserService.AuthUser;
import jakarta.servlet.http.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    public record LoginRequest(String username, String password) {
        @Override public String toString() { return "LoginRequest[redacted]"; }
    }

    private final UserService users;
    private final SecurityActorContext actor;
    private final CookieCsrfTokenRepository tokens;
    private final HttpSessionSecurityContextRepository contexts;

    public AuthController(UserService users, SecurityActorContext actor, CookieCsrfTokenRepository tokens,
                          HttpSessionSecurityContextRepository contexts) {
        this.users = users;
        this.actor = actor;
        this.tokens = tokens;
        this.contexts = contexts;
    }

    @GetMapping("/csrf")
    public ApiResponse<Void> csrf() { return ApiResponse.ok(null); }

    @GetMapping("/me")
    public ApiResponse<AuthUser> me() { return ApiResponse.ok(actor.user()); }

    @PostMapping("/login")
    public ApiResponse<AuthUser> login(@RequestBody LoginRequest body, HttpServletRequest req, HttpServletResponse res) {
        if (actor.user() == UserService.DEV) return me();
        req.setAttribute("bdp.login.username", body.username());
        var login = users.authenticate(body.username(), body.password());
        var old = req.getSession(false);
        if (old != null) old.invalidate();
        var session = req.getSession(true);
        session.setAttribute(SessionEpochValidationFilter.USER_ID, login.user().id());
        session.setAttribute(SessionEpochValidationFilter.EPOCH, login.epoch());
        SessionEpochValidationFilter.bind(login.user(), req);
        contexts.saveContext(SecurityContextHolder.getContext(), req, res);
        var token = tokens.generateToken(req);
        session.setAttribute(CsrfCookieFilter.PIN, token.getToken());
        tokens.saveToken(token, req, res);
        return ApiResponse.ok(login.user());
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(HttpServletRequest req, HttpServletResponse res) {
        var session = req.getSession(false);
        SecurityContextHolder.clearContext();
        if (session != null) session.invalidate();
        tokens.saveToken(tokens.generateToken(req), req, res);
        return ApiResponse.ok(null);
    }
}
