package com.bdp.offline;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.security.RequirePermission;
import org.springframework.web.bind.annotation.*;

/** 批次管理入口。環境由控制面解析，重跑、級聯與 Shell 的額外權限由服務逐項核驗。 */
@RestController
@RequestMapping("/api/v1/offline-tasks/batches")
public class BatchController {
    private final BatchService service;
    private final OfflineAccess access;

    public BatchController(BatchService service, OfflineAccess access) {
        this.service = service;
        this.access = access;
    }

    @GetMapping
    @RequirePermission("scheduler:instance:view")
    ApiResponse<?> list() {
        return ApiResponse.ok(service.list());
    }

    @GetMapping("/downstream")
    @RequirePermission("scheduler:instance:view")
    ApiResponse<?> downstream(@RequestParam long taskId) {
        return ApiResponse.ok(service.downstream(access.environment(), taskId));
    }

    @PostMapping("/preview")
    @RequirePermission("scheduler:backfill:create")
    ApiResponse<?> preview(@RequestBody BatchService.Request request) {
        return ApiResponse.ok(service.preview(request));
    }

    @PostMapping
    @RequirePermission("scheduler:backfill:create")
    ApiResponse<?> submit(@RequestBody BatchService.Request request) {
        return ApiResponse.ok(service.submit(request));
    }

    @PostMapping("/{id}/pause")
    @RequirePermission("scheduler:backfill:cancel")
    ApiResponse<?> pause(@PathVariable long id) {
        service.pause(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/resume")
    @RequirePermission("scheduler:backfill:create")
    ApiResponse<?> resume(@PathVariable long id) {
        service.resume(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/cancel")
    @RequirePermission("scheduler:backfill:cancel")
    ApiResponse<?> cancel(@PathVariable long id) {
        service.cancel(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/retry")
    @RequirePermission("scheduler:backfill:create")
    ApiResponse<?> retry(@PathVariable long id,@RequestParam(name="expected",required=false) Integer expected) {
        return ApiResponse.ok(service.retry(id,expected));
    }
}
