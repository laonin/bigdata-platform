package com.bdp.jobops.controller;

import com.bdp.common.api.ApiResponse;
import com.bdp.jobops.dto.*;
import com.bdp.jobops.service.ComputeJobService;

import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/jobs")
public class ComputeJobController {
    private final ComputeJobService service;

    public ComputeJobController(ComputeJobService service) {
        this.service = service;
    }

    @PostMapping
    public ApiResponse<ComputeJobResponse> launch(
            @RequestBody ComputeJobLaunchRequest r,
            @RequestHeader(value = "X-BDP-Environment", required = false) String h) {
        return ApiResponse.ok(service.launchJob(r, h));
    }

    @GetMapping
    public ApiResponse<List<ComputeJobResponse>> list(
            @RequestHeader(value = "X-BDP-Environment", required = false) String h,
            @RequestParam(value = "environment", required = false) String q) {
        return ApiResponse.ok(service.listJobs(h, q));
    }

    @GetMapping("/{id}")
    public ApiResponse<ComputeJobResponse> get(
            @PathVariable("id") Long id,
            @RequestHeader(value = "X-BDP-Environment", required = false) String h,
            @RequestParam(value = "environment", required = false) String q) {
        return ApiResponse.ok(service.getJob(id, h, q));
    }

    @PostMapping("/{id}/sync")
    public ApiResponse<ComputeJobResponse> sync(
            @PathVariable("id") Long id,
            @RequestHeader(value = "X-BDP-Environment", required = false) String h) {
        return ApiResponse.ok(service.syncStatus(id, h));
    }

    public record Reconciliation(Long attemptId, String externalAppId) {}

    @PostMapping("/{id}/reconcile")
    public ApiResponse<ComputeJobResponse> reconcile(
            @PathVariable("id") Long id,
            @RequestBody Reconciliation request,
            @RequestHeader(value = "X-BDP-Environment", required = false) String header) {
        return ApiResponse.ok(
                service.reconcileApplication(
                        id, header, request.attemptId(), request.externalAppId()));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<ComputeJobResponse> cancel(
            @PathVariable("id") Long id,
            @RequestHeader(value = "X-BDP-Environment", required = false) String h) {
        return ApiResponse.ok(service.cancelJob(id, h));
    }
}
