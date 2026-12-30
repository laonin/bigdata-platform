package com.bdp.server.config;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.security.RequirePermission;
import com.bdp.explorer.doris.DorisExplorerService;
import com.bdp.explorer.doris.DorisExplorerService.DorisSqlQueryResponse;
import com.bdp.offline.EditorRunController;
import com.bdp.offline.EditorRunService;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Read-only studio result channel. Never queue, log or persist response rows. */
@RestController
@RequestMapping("/api/v1/offline-tasks")
public class EditorQueryController {
    private final EditorRunService runs;
    private final DorisExplorerService explorer;

    public EditorQueryController(EditorRunService runs,DorisExplorerService explorer) {
        this.runs=runs;
        this.explorer=explorer;
    }

    @PostMapping("/{id}/editor-query")
    @RequirePermission("explorer:doris:sql")
    public ResponseEntity<ApiResponse<DorisSqlQueryResponse>> query(@PathVariable("id") long id,@RequestBody JsonNode body) {
        var input=EditorRunController.input(body,true);
        String sql=body.get("script").textValue();
        var target=runs.queryTarget(id,input,sql);
        var result=explorer.executeRegisteredSql(target.environment(),target.cluster(),target.physicalClusterId(),
                new DorisExplorerService.DorisSqlQueryRequest(sql,target.database(),200));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(result));
    }
}
