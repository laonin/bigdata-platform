package com.bdp.offline;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.security.RequirePermission;
import org.springframework.web.bind.annotation.*;

/** 基表水位與跨子系統血緣查詢共用環境邊界，禁止只靠離線可見性推導特徵與作業資料。 */
@RestController
@RequestMapping("/api/v1/offline-tasks/{id}")
public class LineageController {
    private final OfflineAccess access;
    private final FeatureLineage features;
    private final TableReadiness readiness;

    public LineageController(OfflineAccess access, FeatureLineage features, TableReadiness readiness) {
        this.access = access;
        this.features = features;
        this.readiness = readiness;
    }

    @GetMapping("/features")
    @RequirePermission("scheduler:lineage:view")
    ApiResponse<?> features(@PathVariable long id) {
        access.require("features:feature:view");
        access.require("jobs:job:view");
        return ApiResponse.ok(features.links(access.environment(), id));
    }

    @GetMapping("/readiness")
    @RequirePermission("scheduler:lineage:view")
    ApiResponse<?> inputs(@PathVariable long id, @RequestParam int versionNo) {
        return ApiResponse.ok(readiness.inputs(access.environment(), id, versionNo));
    }

    @PutMapping("/readiness")
    @RequirePermission("scheduler:lineage:manage")
    ApiResponse<?> signal(@PathVariable long id, @RequestBody TableReadiness.Signal signal) {
        access.require("scheduler:task:schedule");
        return ApiResponse.ok(readiness.signal(access.environment(), id, signal));
    }
}
