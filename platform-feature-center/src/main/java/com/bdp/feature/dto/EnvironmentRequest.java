package com.bdp.feature.dto;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.exception.BdpException;

public class EnvironmentRequest {
    private String environmentCode;
    private Long environmentId;

    public String getEnvironmentCode() { return environmentCode; }
    public void setEnvironmentCode(String value) { environmentCode = value; }
    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long value) { environmentId = value; }

    public static EnvironmentContext mutation(EnvironmentContextResolver resolver, String header, EnvironmentRequest body) {
        var context = resolver.resolveForMutation(header, body == null ? null : body.environmentCode);
        if (body != null && body.environmentId != null && !body.environmentId.equals(context.environmentId()))
            throw new BdpException("ENV_CONTEXT_MISMATCH", "Environment ID conflicts with header", 400);
        return context;
    }

    public static EnvironmentRequest fromFields(java.util.Map<String, String> fields) {
        var body = new EnvironmentRequest();
        body.setEnvironmentCode(fields.get("environmentCode"));
        try {
            if (fields.get("environmentId") != null) body.setEnvironmentId(Long.valueOf(fields.get("environmentId")));
        } catch (NumberFormatException ex) {
            throw new BdpException("ENV_CONTEXT_MISMATCH", "Invalid environment ID", 400);
        }
        return body;
    }
}
