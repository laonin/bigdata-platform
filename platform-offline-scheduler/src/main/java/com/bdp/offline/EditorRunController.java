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

    @PostMapping("/{id}/editor-runs")
    @RequirePermission("scheduler:task:testrun")
    public ApiResponse<Long> run(@PathVariable("id") long id, @RequestBody JsonNode body) {
        // 不接受 Jackson 將數字或字串強制轉為寫入確認，也不截斷小數修訂號。
        check(body != null && body.isObject() && body.size() == 6
                && positiveId(body.path("revision")) && positiveId(body.path("datasourceId"))
                && body.path("engine").isTextual() && body.path("script").isTextual()
                && body.path("confirmWrite").isBoolean() && body.path("requestId").isTextual()
                && UUID_FORMAT.matcher(body.get("requestId").textValue()).matches(), "INVALID_EDITOR_RUN");
        var request = new EditorRunService.Request(body.get("revision").longValue(), body.get("engine").textValue(),
                body.get("datasourceId").longValue(), body.get("script").textValue(),
                UUID.fromString(body.get("requestId").textValue()), body.get("confirmWrite").booleanValue());
        return ApiResponse.ok(service.submit(id, request));
    }

    private static boolean positiveId(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0;
    }
}
