package com.bdp.feature.service;

import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.common.exception.BdpException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class FeatureEnvironmentSupport {
    private final EnvironmentContextResolver resolver;
    private final MaintenanceGateService gate;
    private final JdbcTemplate jdbc;
    public FeatureEnvironmentSupport(EnvironmentContextResolver resolver, MaintenanceGateService gate, JdbcTemplate jdbc) {
        this.resolver = resolver; this.gate = gate; this.jdbc = jdbc;
    }
    public Long id() {
        var context = EnvironmentContextHolder.get();
        return context == null ? resolver.resolveUniqueDefaultEnvironment().environmentId() : context.environmentId();
    }
    public <T> T inEnvironment(Long environmentId, java.util.function.Supplier<T> work) {
        var previous = EnvironmentContextHolder.get();
        var context = resolver.resolveActiveById(environmentId);
        EnvironmentContextHolder.set(context);
        try { return work.get(); } finally { EnvironmentContextHolder.set(previous); }
    }
    public void mutation() { gate.assertReadyForMutation(); }
    public java.util.List<Long> activeEnvironmentIds() {
        return jdbc.queryForList("SELECT id FROM bdp_environment WHERE status = 'ACTIVE' ORDER BY id", Long.class);
    }
    public boolean locked() { return gate.isLocked(); }
    public void check(Long actual, String type, Object resource) { check(id(), actual, type, resource); }
    public void check(Long expected, Long actual, String type, Object resource) {
        resolver.requireSameEnvironment(expected, actual, type, resource);
    }
    public void job(Long env, Long jobId) {
        if (jobId == null) return;
        var ids = jdbc.queryForList("SELECT environment_id FROM bdp_compute_job WHERE id = ?", Long.class, jobId);
        if (ids.isEmpty()) throw new BdpException("JOB_NOT_FOUND", "Job not found", 404);
        check(env, ids.get(0), "JOB", jobId);
    }
}
