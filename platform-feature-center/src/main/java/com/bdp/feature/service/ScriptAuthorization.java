package com.bdp.feature.service;

import com.bdp.common.exception.BdpException;
import java.util.Map;

final class ScriptAuthorization {
    private ScriptAuthorization() {}

    static BdpException denied() {
        return new BdpException("CUSTOM_SCRIPT_REQUIRES_ADMIN", "Custom Python scripts require ADMIN approval", 403);
    }

    static String authorize(String script, String digest, String origin, boolean admin) {
        boolean template = "COMPILER_TEMPLATE".equals(origin) && digest != null && !digest.isBlank()
                && script != null && !script.isBlank()
                && ScriptDigestHelper.sha256Normalized(script).equals(digest);
        if (!template && !admin) throw denied();
        return template ? "COMPILER_TEMPLATE" : "ADMIN_CUSTOM";
    }

    static void checkPayload(Map<String, Object> payload, FeatureActorContext actor) {
        boolean custom = Boolean.TRUE.equals(payload.get("allowCustomScript"));
        if (custom && (actor == null || !actor.isAdmin())) throw denied();
        authorize((String) payload.get("pythonScript"), (String) payload.get("templateDigest"),
                "COMPILER_TEMPLATE", custom);
    }
}
