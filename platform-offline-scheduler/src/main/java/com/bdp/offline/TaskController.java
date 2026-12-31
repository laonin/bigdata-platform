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

/** 開發工作台，腳本執行一律透過實例佇列。 */
@RestController
@RequestMapping("/api/v1/offline-tasks")
public class TaskController {
    private final TaskService service;
    private final TaskStore store;
    private final OfflineAccess access;
    private final SourceCatalog catalog;
    private final TaskGraph graph;

    public TaskController(TaskService service,TaskStore store,OfflineAccess access,SourceCatalog catalog,TaskGraph graph) {
        this.service=service;
        this.store=store;
        this.access=access;
        this.catalog=catalog;
        this.graph=graph;
    }

    /** 列出環境內未刪除的任務。 */
    @GetMapping
    @RequirePermission("scheduler:task:view")
    ApiResponse<?> list() {
        return ApiResponse.ok(store.list(access.environment()));
    }

    /** 讀取多層目錄。 */
    @GetMapping("/folders")
    @RequirePermission("scheduler:task:view")
    ApiResponse<?> folders() {
        return ApiResponse.ok(store.folders(access.environment()));
    }

    /** 驗證父目錄後建立目錄。 */
    @PostMapping("/folders")
    @RequirePermission("scheduler:task:create")
    ApiResponse<?> folder(@RequestBody Folder folder) {
        return ApiResponse.ok(service.createFolder(folder));
    }

    /** 移動目錄本身，不重寫子目錄或任務。 */
    @PutMapping("/folders/{id}")
    @RequirePermission("scheduler:task:edit")
    ApiResponse<?> moveFolder(@PathVariable long id,@RequestBody FolderMove move) {
        return ApiResponse.ok(service.moveFolder(id,move));
    }

    /** 只刪除指定環境下仍為空的目錄。 */
    @DeleteMapping("/folders/{id}")
    @RequirePermission("scheduler:task:delete")
    ApiResponse<?> deleteFolder(@PathVariable long id,@RequestParam long expectedParentId) {
        service.deleteFolder(id,expectedParentId);
        return ApiResponse.ok(null);
    }

    /** 僅提供不含憑證的執行來源。 */
    @GetMapping("/sources")
    @RequirePermission("scheduler:task:view")
    ApiResponse<?> sources() {
        return ApiResponse.ok(catalog.visible(access.environment()));
    }

    /** 建立獨立草稿。 */
    @PostMapping
    @RequirePermission("scheduler:task:create")
    ApiResponse<?> create(@RequestBody Edit edit) {
        return ApiResponse.ok(service.save(0,edit));
    }

    /** 依修訂號更新草稿。 */
    @PutMapping("/{id}")
    @RequirePermission("scheduler:task:edit")
    ApiResponse<?> update(@PathVariable long id,@RequestBody Edit edit) {
        return ApiResponse.ok(service.save(id,edit));
    }

    /** 回傳不可變版本供比較。 */
    @GetMapping("/{id}/versions")
    @RequirePermission("scheduler:task:view")
    ApiResponse<?> versions(@PathVariable long id) {
        return ApiResponse.ok(store.versions(access.environment(),id));
    }

    /** 以指定業務時間預覽參數與下一週期。 */
    @PostMapping("/preview")
    @RequirePermission("scheduler:task:view")
    ApiResponse<?> preview(@RequestBody Preview input) {
        Draft d=input.draft();
        return ApiResponse.ok(Map.of("script",Schedule.render(d.script(),d.params(),d.zone(),input.bizTime()),
                "fires",Schedule.preview(d.cron(),d.zone(),input.bizTime())));
    }

    /** 回傳候選及差異，不修改人工決策。 */
    @PostMapping("/lineage")
    @RequirePermission("scheduler:lineage:view")
    ApiResponse<?> lineage(@RequestBody Analysis input) {
        if (input.id()!=0) store.task(access.environment(),input.id());
        return ApiResponse.ok(graph.analyze(access.environment(),input.id(),input.draft()));
    }

    /** 預檢後發佈指定修訂；支援可選冪等鍵避免網路未知狀態重試產生重複版本。 */
    @PostMapping("/{id}/publish")
    @RequirePermission("scheduler:task:publish")
    ApiResponse<?> publish(@PathVariable long id,@RequestParam long revision,
                           @RequestParam(name="requestId",required=false) String requestId,
                           @RequestHeader(name="Idempotency-Key",required=false) String idempotencyKey) {
        String key = (requestId!=null && !requestId.isBlank()) ? requestId : idempotencyKey;
        if (key!=null && !key.isBlank()) {
            Task existing = service.findPublished(id,revision,key);
            if (existing!=null) return ApiResponse.ok(existing);
        }
        service.preflight(id,revision);
        return ApiResponse.ok(service.publish(id,revision,key));
    }

    /** 發佈逾時或 503 後對帳指定修訂是否已成功發佈。 */
    @GetMapping("/{id}/publish-reconcile")
    @RequirePermission("scheduler:task:publish")
    ApiResponse<?> reconcilePublish(@PathVariable long id,@RequestParam long revision,
                                    @RequestParam(name="requestId",required=false) String requestId,
                                    @RequestHeader(name="Idempotency-Key",required=false) String idempotencyKey) {
        String key = (requestId!=null && !requestId.isBlank()) ? requestId : idempotencyKey;
        return ApiResponse.ok(service.reconcilePublish(id,revision,key));
    }

    /** 試跑逾時或斷線後唯讀對帳該 requestId 是否已入隊受理。 */
    @GetMapping("/{id}/testrun-reconcile")
    @RequirePermission("scheduler:task:testrun")
    ApiResponse<TaskService.TrialReconcileResult> reconcileTrial(
            @PathVariable long id,
            @RequestParam(name="requestId",required=false) String requestId) {
        check(requestId!=null && requestId.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"),
                "INVALID_TRIAL_REQUEST");
        return ApiResponse.ok(service.reconcileTrial(id,UUID.fromString(requestId)));
    }

    /** 預檢後建立試跑實例。 */
    @PostMapping("/{id}/testrun")
    @RequirePermission("scheduler:task:testrun")
    ApiResponse<Long> trial(@PathVariable long id,@RequestParam long revision,
                            @RequestParam(name="requestId",required=false) String requestId) {
        check(requestId!=null && requestId.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"),
                "INVALID_TRIAL_REQUEST");
        UUID key = UUID.fromString(requestId);
        Long prior = service.findTrial(id,revision,key);
        if (prior!=null) return ApiResponse.ok(prior);
        service.preflight(id,revision);
        return ApiResponse.ok(service.trial(id,revision,key));
    }

    /** 停用並保留可追溯歷史。 */
    @DeleteMapping("/{id}")
    @RequirePermission("scheduler:task:delete")
    ApiResponse<?> delete(@PathVariable long id,@RequestParam long revision) {
        service.change(id,revision,"DELETED");
        return ApiResponse.ok(null);
    }

    /** 暫停未來週期。 */
    @PostMapping("/{id}/pause")
    @RequirePermission("scheduler:task:schedule")
    ApiResponse<?> pause(@PathVariable long id,@RequestParam long revision) {
        service.change(id,revision,"PAUSED");
        return ApiResponse.ok(null);
    }

    /** 恢復正式版排程。 */
    @PostMapping("/{id}/resume")
    @RequirePermission("scheduler:task:schedule")
    ApiResponse<?> resume(@PathVariable long id,@RequestParam long revision) {
        service.change(id,revision,"ACTIVE");
        return ApiResponse.ok(null);
    }

    @ExceptionHandler({IllegalArgumentException.class,java.time.DateTimeException.class})
    @ResponseStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
    ApiResponse<?> invalid() {
        return ApiResponse.fail("INVALID_TASK","請核對時間、參數與依賴");
    }

    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    @ResponseStatus(org.springframework.http.HttpStatus.CONFLICT)
    ApiResponse<?> duplicate() {
        return ApiResponse.fail("DUPLICATE_TASK","編碼、目錄或依賴重複");
    }
}
