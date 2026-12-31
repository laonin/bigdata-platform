package com.bdp.cluster.controller;

import com.bdp.common.security.RequirePermission;

import com.bdp.cluster.dto.EnvironmentRequest;
import com.bdp.cluster.dto.EnvironmentResponse;
import com.bdp.cluster.service.EnvironmentService;
import com.bdp.common.api.ApiResponse;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * REST controller managing platform deployment environments ({@code /api/v1/environments}).
 */
@RestController
@RequestMapping("/api/v1/environments")
public class EnvironmentController {

    private final EnvironmentService environmentService;

    // The previous default can change after both clients passed their target
    // row version checks. The service transaction has already rolled back.
    @ExceptionHandler(OptimisticLockingFailureException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiResponse<Void> concurrentUpdate() {
        return ApiResponse.fail("OPTIMISTIC_LOCK_CONFLICT", "Environment changed. Refresh and review the current default.");
    }

    public EnvironmentController(EnvironmentService environmentService) {
        this.environmentService = environmentService;
    }

    @RequirePermission("admin:environment:view")
    @GetMapping
    public ApiResponse<List<EnvironmentResponse>> list() {
        return ApiResponse.ok(environmentService.listEnvironments());
    }

    @RequirePermission("admin:environment:view")
    @GetMapping("/{id}")
    public ApiResponse<EnvironmentResponse> getById(@PathVariable("id") Long id) {
        return ApiResponse.ok(environmentService.getById(id));
    }

    @RequirePermission("admin:environment:manage")
    @PostMapping
    public ApiResponse<EnvironmentResponse> create(@RequestBody EnvironmentRequest request) {
        return ApiResponse.ok(environmentService.create(request));
    }

    @RequirePermission("admin:environment:manage")
    @PutMapping("/{id}")
    public ApiResponse<EnvironmentResponse> update(@PathVariable("id") Long id,
                                                   @RequestBody EnvironmentRequest request) {
        return ApiResponse.ok(environmentService.update(id, request));
    }

    @RequirePermission("admin:environment:manage")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable("id") Long id) {
        environmentService.delete(id);
        return ApiResponse.ok("deleted", null);
    }
}
