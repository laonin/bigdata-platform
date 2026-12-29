package com.bdp.server.security;

import com.bdp.common.security.RequirePermission;
import com.bdp.cluster.controller.EnvironmentController;
import com.bdp.cluster.dto.EnvironmentResponse;
import com.bdp.common.api.ApiResponse;
import com.bdp.common.exception.BdpException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.*;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.*;
import java.util.List;

/** 與 MVC 使用相同路由表，未映射路徑或新增端點漏標一律拒絕。 */
@RestControllerAdvice(assignableTypes=EnvironmentController.class)
public class EndpointPolicy implements ResponseBodyAdvice<Object> {
    private final PermissionPolicy policy;
    private final ObjectProvider<RequestMappingHandlerMapping> mappings;

    public EndpointPolicy(PermissionPolicy policy,
            @Qualifier("requestMappingHandlerMapping") ObjectProvider<RequestMappingHandlerMapping> mappings) {
        this.policy = policy;
        this.mappings = mappings;
    }

    /** 在讀取業務請求體前比對精確方法與權限。保留 Spring Security 的 401、403 及 CSRF 處理。 */
    public AuthorizationDecision authorize(HttpServletRequest request) {
        try {
            var chain = mappings.getObject().getHandler(request);
            if (chain != null && chain.getHandler() instanceof HandlerMethod method) {
                var permission = method.getMethodAnnotation(RequirePermission.class);
                if (permission == null) return new AuthorizationDecision(false);
                String code = permission.value();
                if ("admin:environment:view".equals(code)) {
                    // 環境選擇器必須能列出非預設環境，回應按環境逐項過濾。
                    return new AuthorizationDecision(policy.hasEnvironmentAccess());
                }
                String scope = PermissionPolicy.global(code) ? "ALL" : String.valueOf(policy.environment(request));
                return new AuthorizationDecision(policy.current(scope).contains(code));
            }
        } catch (Exception ex) {
            // 包括無匹配方法、環境衝突、政策資料庫故障。不要把原始參數或 JDBC 例外回寫。
            request.setAttribute("bdp.audit.failed", ex.getClass().getSimpleName());
        }
        return new AuthorizationDecision(false);
    }

    /** 僅對環境的讀取回應套用可見性過濾，變更操作另有治理權限。 */
    @Override
    public boolean supports(MethodParameter method, Class<? extends HttpMessageConverter<?>> converter) {
        return method.hasMethodAnnotation(org.springframework.web.bind.annotation.GetMapping.class);
    }

    /** 僅返回使用者可見的環境，防止利用單筆路由讀到其他環境。 */
    @Override
    public Object beforeBodyWrite(Object body, MethodParameter method, MediaType media,
            Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request, ServerHttpResponse response) {
        if (body instanceof ApiResponse<?> api) {
            if (api.getData() instanceof List<?> list)
                return ApiResponse.ok(list.stream().filter(e -> e instanceof EnvironmentResponse env &&
                        policy.visible(env.getId())).toList());
            if (api.getData() instanceof EnvironmentResponse env && !policy.visible(env.getId()))
                throw new BdpException("FORBIDDEN","不可存取此環境",403);
        }
        return body;
    }
}
