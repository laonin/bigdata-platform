package com.bdp.server.security;

import com.bdp.common.api.ApiResponse;
import com.bdp.jobops.dto.ComputeJobResponse;
import org.springframework.beans.BeanWrapperImpl;
import org.springframework.core.MethodParameter;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.*;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.List;

@ControllerAdvice
public class AuditResponseAdvice implements ResponseBodyAdvice<ApiResponse<?>> {
    @Override
    public boolean supports(MethodParameter type, Class<? extends HttpMessageConverter<?>> converter) {
        return type.getParameterType() == ApiResponse.class;
    }

    @Override
    public ApiResponse<?> beforeBodyWrite(ApiResponse<?> body, MethodParameter type, MediaType media,
            Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request, ServerHttpResponse response) {
        if (!(request instanceof ServletServerHttpRequest servlet) || request.getMethod() == HttpMethod.GET
                || body == null || body.getData() == null) return body;
        var req = servlet.getServletRequest();
        if (body.isSuccess() && request.getMethod() == HttpMethod.POST
                && req.getRequestURI().startsWith(req.getContextPath() + "/api/v1/offline-tasks/"))
            OfflineAudit.capture(req, body.getData());
        var bean = new BeanWrapperImpl(body.getData());
        for (String field : List.of("id", "draftId", "sessionId", "clusterId", "featureId")) {
            if (bean.isReadableProperty(field) && bean.getPropertyValue(field) != null) {
                req.setAttribute("bdp.audit.id", bean.getPropertyValue(field));
                break;
            }
        }
        if (bean.isReadableProperty("envCode")) req.setAttribute("bdp.audit.environment", bean.getPropertyValue("envCode"));
        if (body.getData() instanceof ComputeJobResponse job && "FAILED".equals(job.getAttemptStatus()))
            req.setAttribute("bdp.audit.failed", true);
        return body;
    }
}
