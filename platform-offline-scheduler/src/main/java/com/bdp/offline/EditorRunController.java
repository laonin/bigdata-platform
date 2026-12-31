package com.bdp.offline;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.security.RequirePermission;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;
import java.util.regex.Pattern;

import static com.bdp.offline.Tasks.check;

/** 僅提交編輯器中的單句 SQL，不經過草稿保存或發佈。 */
@RestController
@RequestMapping("/api/v1/offline-tasks")
public class EditorRunController {
    private static final Pattern UUID_FORMAT = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private final EditorRunService service;

    public EditorRunController(EditorRunService service) {
        this.service = service;
    }

    @PostMapping("/{id}/editor-preview")
    @RequirePermission("scheduler:task:testrun")
    public ApiResponse<EditorRunService.Preview> preview(@PathVariable("id") long id,@RequestBody JsonNode body) {
        return ApiResponse.ok(service.preview(id,input(body,false)));
    }

    public static EditorRunService.Input input(JsonNode body,boolean query) {
        check(body!=null && body.isObject() && body.size()==(query?5:4) &&
                positiveId(body.path("revision")) && positiveId(body.path("datasourceId")) &&
                body.path("engine").isTextual() && (!query || body.path("script").isTextual()),"INVALID_EDITOR_RUN");
        return new EditorRunService.Input(body.get("revision").longValue(),body.get("engine").textValue(),
                body.get("datasourceId").longValue(),context(body.path("context")));
    }

    private static EditorRunService.Context context(JsonNode value) {
        check(value.isObject() && value.size()==5 && value.path("template").isTextual() &&
                value.path("bizTime").isIntegralNumber() && value.path("bizTime").canConvertToLong() &&
                value.path("database").isTextual() && value.path("physicalClusterId").isTextual() &&
                value.path("zone").isTextual(),"INVALID_EDITOR_CONTEXT");
        return new EditorRunService.Context(value.get("template").textValue(),value.get("bizTime").longValue(),
                value.get("zone").textValue(),value.get("database").textValue(),value.get("physicalClusterId").textValue());
    }

    @GetMapping("/{id}/editor-runs/reconcile")
    @RequirePermission("scheduler:task:testrun")
    public ApiResponse<EditorRunService.ReconcileResult> reconcile(
            @PathVariable("id") long id,
            @RequestParam(name = "requestId", required = false) String requestId) {
        check(requestId != null && UUID_FORMAT.matcher(requestId).matches(), "INVALID_EDITOR_RUN");
        return ApiResponse.ok(service.reconcile(id, UUID.fromString(requestId)));
    }

    @PostMapping("/{id}/editor-runs")
    @RequirePermission("scheduler:task:testrun")
    public ApiResponse<Long> run(@PathVariable("id") long id, @RequestBody JsonNode body) {
        // 不接受 Jackson 將數字或字串強制轉為寫入確認，也不截斷小數修訂號。
        check(body != null && body.isObject() && body.size() == (body.has("context")?7:6)
                && positiveId(body.path("revision")) && positiveId(body.path("datasourceId"))
                && body.path("engine").isTextual() && body.path("script").isTextual()
                && body.path("confirmWrite").isBoolean() && body.path("requestId").isTextual()
                && UUID_FORMAT.matcher(body.get("requestId").textValue()).matches(), "INVALID_EDITOR_RUN");
        var request = new EditorRunService.Request(body.get("revision").longValue(), body.get("engine").textValue(),
                body.get("datasourceId").longValue(), body.get("script").textValue(),
                UUID.fromString(body.get("requestId").textValue()), body.get("confirmWrite").booleanValue(),
                body.has("context")?context(body.get("context")):null);
        return ApiResponse.ok(service.submit(id, request));
    }

    private static boolean positiveId(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0;
    }
}
