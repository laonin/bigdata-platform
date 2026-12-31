package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.engine.Schedule;
import com.bdp.offline.lineage.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

import static com.bdp.offline.Tasks.*;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.security.RequirePermission;
import org.springframework.web.bind.annotation.*;

/** 運維端點以環境限定實例及其附屬日誌。 */
@RestController
@RequestMapping("/api/v1/offline-tasks")
public class RunController {
    private final OfflineAccess access;
    private final RunStore runs;

    private final LostReconciliation recovery;

    public RunController(OfflineAccess access,RunStore runs,LostReconciliation recovery) {
        this.access=access;
        this.runs=runs;
        this.recovery=recovery;
    }

    /** 依實例識別倒序分頁。 */
    @GetMapping("/instances")
    @RequirePermission("scheduler:instance:view")
    ApiResponse<?> instances(@RequestParam(defaultValue="9223372036854775807") long before) {
        return ApiResponse.ok(runs.list(access.environment(),before));
    }

    /** 按嘗試及片段序號續讀。 */
    @GetMapping("/instances/{id}/logs")
    @RequirePermission("scheduler:instance:log")
    ApiResponse<?> logs(@PathVariable long id,@RequestParam(defaultValue="0") int attempt,@RequestParam(defaultValue="0") long after) {
        return ApiResponse.ok(runs.logs(access.environment(),id,attempt,after));
    }

    /** 人工核對失聯的原派發，僅附加缺失的日誌，不改寫實例或嘗試。 */
    @PostMapping("/instances/{id}/reconcile")
    @RequirePermission("scheduler:instance:log")
    ApiResponse<?> reconcile(@PathVariable long id,@RequestParam int attempt) {
        return ApiResponse.ok(recovery.check(id,attempt));
    }

    /** 申請終止指定實例。 */
    @PostMapping("/instances/{id}/kill")
    @RequirePermission("scheduler:instance:kill")
    ApiResponse<?> kill(@PathVariable long id) {
        runs.kill(access.environment(),id);
        return ApiResponse.ok(null);
    }

    @org.springframework.beans.factory.annotation.Value("${bdp.scheduler.enabled:false}")
    private boolean enabled;

    /** 僅向運維檢視者說明本機派發狀態，不能據此推斷其他控制面的工作負載。 */
    @GetMapping("/runtime")
    @RequirePermission("scheduler:instance:view")
    ApiResponse<?> runtime() {
        return ApiResponse.ok(Map.of("enabled",enabled));
    }

    /** 查看共享節點心跳與容量。 */
    @GetMapping("/workers")
    @RequirePermission("scheduler:instance:view")
    ApiResponse<?> workers() {
        return ApiResponse.ok(runs.workers());
    }
}
