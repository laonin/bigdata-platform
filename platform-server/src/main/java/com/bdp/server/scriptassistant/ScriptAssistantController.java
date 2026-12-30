package com.bdp.server.scriptassistant;

import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.api.ApiResponse;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.RequirePermission;
import com.bdp.server.security.PermissionPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Set;

@RestController
public class ScriptAssistantController {
    private static final String DIALOGUE = "features:ai:dialogue";
    private static final Set<String> FIELDS = Set.of("taskId", "engine", "datasourceId", "prompt", "script");
    private static final Set<String> ENGINES = Set.of("DORIS_SQL", "MYSQL_SQL", "STARROCKS_SQL", "HIVE_SQL");
    // Includes room for JSON unicode escapes. Also enforced for chunked requests.
    private static final int MAX_BODY_BYTES = 96 * 1024;

    private final EnvironmentContextResolver environments;
    private final PermissionPolicy permissions;
    private final LocalScriptAssistant assistant;

    public ScriptAssistantController(EnvironmentContextResolver environments, PermissionPolicy permissions,
                                     LocalScriptAssistant assistant) {
        this.environments = environments;
        this.permissions = permissions;
        this.assistant = assistant;
    }

    @RequirePermission(DIALOGUE)
    @PostMapping(value = "/api/v1/offline-tasks/script-assistant", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<LocalScriptAssistant.Candidate> suggest(HttpServletRequest request) {
        var env = environments.resolveForMutation(request.getHeader(EnvironmentContextResolver.HEADER_NAME),
                request.getParameter(EnvironmentContextResolver.QUERY_PARAM_NAME));
        JsonNode body = readBody(request);
        JsonNode task = body.path("taskId");
        if (!task.isIntegralNumber() || !task.canConvertToLong() || task.longValue() < 0) {
            throw new BdpException("INVALID_ARGUMENT", "請提供有效的任務編號，新任務請填 0。");
        }
        String action = task.longValue() == 0 ? "scheduler:task:create" : "scheduler:task:edit";
        var grants = permissions.current(env.environmentId().toString());
        if (!grants.contains(DIALOGUE) || !grants.contains(action)) {
            throw new BdpException("FORBIDDEN", "需要此環境的 AI 對話及對應的任務新增或編輯權限。", 403);
        }

        // IDs are UI context only. Neither is used to load data or included in the model input.
        JsonNode source = body.path("datasourceId");
        if (!source.isMissingNode() && !source.isNull() && (!source.isIntegralNumber() || !source.canConvertToLong())) {
            throw new BdpException("INVALID_ARGUMENT", "資料來源編號必須是整數或 null。");
        }
        String engine = body.path("engine").textValue();
        if (engine == null || !ENGINES.contains(engine)) {
            throw new BdpException("INVALID_ARGUMENT", "腳本助手只支援 Doris、MySQL、StarRocks 或 Hive SQL。");
        }
        String prompt = body.path("prompt").textValue();
        if (prompt == null || prompt.isBlank() || prompt.length() > 2000) {
            throw new BdpException("INVALID_ARGUMENT", "請輸入 1 至 2000 個字元的需求，不能只有空白。");
        }
        String script = body.hasNonNull("script") ? body.get("script").textValue() : "";
        if (script == null || script.length() > LocalScriptAssistant.MAX_SCRIPT) {
            throw new BdpException("INVALID_ARGUMENT", "附加腳本必須是 12000 個字元以內的文字。");
        }
        return ApiResponse.ok(assistant.generate(env, engine, prompt, script));
    }

    private static JsonNode readBody(HttpServletRequest request) {
        try {
            if (request.getContentLengthLong() > MAX_BODY_BYTES) throw tooLarge();
            byte[] bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) throw tooLarge();
            JsonNode body = LocalScriptAssistant.JSON.readTree(bytes);
            if (body != null && body.isObject()) {
                body.fieldNames().forEachRemaining(name -> {
                    if (!FIELDS.contains(name)) throw new BdpException("INVALID_ARGUMENT", "請移除不支援的欄位。");
                });
                return body;
            }
        } catch (IOException ignored) {
            // Never include parser diagnostics or request excerpts.
        }
        throw new BdpException("INVALID_ARGUMENT", "請提供有效的 JSON 物件。");
    }

    private static BdpException tooLarge() {
        return new BdpException("REQUEST_TOO_LARGE", "請縮短需求或附加腳本。", 413);
    }

    // Only fixed assistant messages are safe to show for upstream failures.
    @ExceptionHandler(LocalScriptAssistant.Failure.class)
    ResponseEntity<ApiResponse<Void>> failure(LocalScriptAssistant.Failure error) {
        return ResponseEntity.status(error.getHttpStatus())
                .body(ApiResponse.fail(error.getErrorCode(), error.getMessage()));
    }
}
