package com.bdp.jobops.provider;
import com.bdp.common.spi.ops.*;
import java.time.Instant;
import java.util.*;
final class ProbeReports {
    private ProbeReports() {}
    static ComponentHealthReport base(ComponentInstanceSpec s) {
        var h=new ComponentHealthReport(); h.setInstanceCode(s.getInstanceCode()); h.setComponentType(s.getComponentType());
        h.setDisplayName(s.getDisplayName()); h.setVersion(s.getVersion()); h.setStatus("DOWN"); return h;
    }
    static String scrub(String value, Map<String,Object> secrets) {
        if(value==null) return null;
        for(Object s:secrets.values()) {
            if(s instanceof Map<?,?> m) { for(Object v:m.values()) if(v!=null && !v.toString().isEmpty()) value=value.replace(v.toString(),"******"); }
            else if(s!=null && !s.toString().isEmpty()) value=value.replace(s.toString(),"******");
        }
        return value.replaceAll("(?i)(password|token|secret|authorization)\\s*[:=]\\s*[^,;\\s]+", "$1=******");
    }
    static ComponentHealthReport finish(ComponentHealthReport h, ComponentInstanceSpec s, long start) {
        h.setPhysicalClusterId(scrub(h.getPhysicalClusterId(),s.getSecretConfig())); h.setVersion(scrub(h.getVersion(),s.getSecretConfig()));
        h.setMessage(scrub(h.getMessage(),s.getSecretConfig()));
        Map<String,Object> safe=new LinkedHashMap<>();
        h.getMetrics().forEach((k,v)-> { if(v instanceof Number || v instanceof Boolean) safe.put(k,v); });
        h.setMetrics(safe); h.setLatencyMs(System.currentTimeMillis()-start); h.setCheckedAt(Instant.now()); return h;
    }
}
