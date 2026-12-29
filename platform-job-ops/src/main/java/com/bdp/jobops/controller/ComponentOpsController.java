package com.bdp.jobops.controller;

import com.bdp.common.security.RequirePermission;
import com.bdp.common.api.ApiResponse;
import com.bdp.common.spi.ops.ComponentHealthReport;
import com.bdp.jobops.service.ComponentOpsService;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
@RestController
@RequestMapping("/api/v1/ops")
public class ComponentOpsController {
    private final ComponentOpsService service;
    public ComponentOpsController(ComponentOpsService service) {this.service=service;}
    @RequirePermission("ops:components:view")
    @GetMapping("/components") @Transactional(readOnly=true)
    public ApiResponse<List<ComponentHealthReport>> inspectAllComponents(
            @RequestHeader(value="X-BDP-Environment",required=false) String h,@RequestParam(value="environment",required=false) String q) {
        return ApiResponse.ok(service.inspectAllComponents(h,q));
    }
    @RequirePermission("ops:components:view")
    @GetMapping("/components/{instanceCode}/health") @Transactional(readOnly=true)
    public ApiResponse<ComponentHealthReport> inspectComponent(@PathVariable("instanceCode") String code,
            @RequestHeader(value="X-BDP-Environment",required=false) String h,@RequestParam(value="environment",required=false) String q) {
        return ApiResponse.ok(service.inspectComponent(code,h,q));
    }
    @RequirePermission("ops:components:probe")
    @PostMapping("/components/probe")
    public ApiResponse<List<ComponentHealthReport>> probeAll(@RequestHeader(value="X-BDP-Environment",required=false) String h) {
        return ApiResponse.ok(service.probeAll(h));
    }
    @RequirePermission("ops:components:probe")
    @PostMapping("/components/{instanceCode}/probe")
    public ApiResponse<ComponentHealthReport> probe(@PathVariable("instanceCode") String code,@RequestHeader(value="X-BDP-Environment",required=false) String h) {
        return ApiResponse.ok(service.probeComponent(code,h));
    }
    @RequirePermission("ops:components:view")
    @GetMapping("/providers") public ApiResponse<List<Map<String,Object>>> providers() {return ApiResponse.ok(service.listRegisteredProviders());}
}
