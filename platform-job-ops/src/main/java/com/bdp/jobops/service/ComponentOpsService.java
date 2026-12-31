package com.bdp.jobops.service;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.dto.ClusterResponse;
import com.bdp.cluster.service.*;
import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.ops.*;
import com.bdp.jobops.repository.BdpComponentInstanceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class ComponentOpsService {
    private static final int MAX_PROBE_THREADS = 6;
    private final BdpComponentInstanceRepository legacy;
    private final ComponentOpsRegistry registry;
    private final ObjectMapper mapper;
    private final ClusterService clusters;
    private final EnvironmentContextResolver environments;
    private final MaintenanceGateService gate;
    private final ExecutorService probeExecutor;

    public ComponentOpsService(BdpComponentInstanceRepository legacy, ComponentOpsRegistry registry, ObjectMapper mapper,
            ClusterService clusters, EnvironmentContextResolver environments, MaintenanceGateService gate) {
        this.legacy=legacy; this.registry=registry; this.mapper=mapper; this.clusters=clusters; this.environments=environments; this.gate=gate;
        AtomicInteger threadSeq = new AtomicInteger(1);
        this.probeExecutor = Executors.newFixedThreadPool(MAX_PROBE_THREADS, r -> {
            Thread t = new Thread(r, "bdp-ops-probe-" + threadSeq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    public void shutdownProbeExecutor() {
        probeExecutor.shutdownNow();
    }

    @Transactional(readOnly=true)
    public List<ComponentHealthReport> inspectAllComponents(String headerEnv,String queryEnv) {
        var ctx=environments.resolveForRead(headerEnv,queryEnv);
        var rows=clusters.listClusters(ctx.environmentId(),null);
        if (!rows.isEmpty()) return rows.stream().map(this::cached).toList();
        // Legacy instances have no environment column: only the migration's default environment owns them.
        if (!ctx.defaultEnv()) return List.of();
        return legacy.findAll().stream().map(e->{
            ComponentHealthReport h;
            try { h=mapper.readValue(e.getLastHealthJson(),ComponentHealthReport.class); }
            catch(Exception ignored) { h=new ComponentHealthReport(); }
            h.setInstanceCode(e.getInstanceCode()); h.setComponentType(e.getComponentType());
            h.setDisplayName(e.getDisplayName()); h.setVersion(e.getVersion()); h.setStatus(e.getStatus()); h.setCheckedAt(e.getLastCheckedAt());
            return h;
        }).toList();
    }
    @Transactional(readOnly=true)
    public ComponentHealthReport inspectComponent(String code,String headerEnv,String queryEnv) {
        return inspectAllComponents(headerEnv,queryEnv).stream().filter(h->code.equals(h.getInstanceCode())).findFirst()
                .orElseThrow(()->new BdpException("OPS_INSTANCE_NOT_FOUND","Component not found in environment",404));
    }
    public List<ComponentHealthReport> probeAll(String headerEnv) {
        var ctx=environments.resolveForMutation(headerEnv,null); gate.assertReadyForMutation();
        var targets=clusters.listClusters(ctx.environmentId(),null);
        if (targets.isEmpty()) return List.of();
        if (targets.size()==1) return List.of(probe(ctx.environmentId(),targets.get(0)));
        EnvironmentContext parentCtx=EnvironmentContextHolder.get();
        EnvironmentContext workerCtx=parentCtx!=null ? parentCtx : ctx;
        List<CompletableFuture<ComponentHealthReport>> futures=new ArrayList<>(targets.size());
        for (ClusterResponse target : targets) {
            futures.add(CompletableFuture.supplyAsync(() -> {
                EnvironmentContextHolder.set(workerCtx);
                try {
                    return probe(ctx.environmentId(),target);
                } catch (BdpException ex) {
                    if ("UPGRADE_MAINTENANCE_LOCKED".equals(ex.getErrorCode())) throw ex;
                    return isolatedProbeFailure(target);
                } catch (RuntimeException ex) {
                    return isolatedProbeFailure(target);
                } finally {
                    EnvironmentContextHolder.clear();
                }
            }, probeExecutor));
        }
        List<ComponentHealthReport> reports=new ArrayList<>(targets.size());
        for (CompletableFuture<ComponentHealthReport> future : futures) {
            try {
                reports.add(future.join());
            } catch (CompletionException ex) {
                if (ex.getCause() instanceof BdpException bdpEx) throw bdpEx;
                if (ex.getCause() instanceof RuntimeException runtimeEx) throw runtimeEx;
                throw ex;
            }
        }
        return reports;
    }
    public ComponentHealthReport probeComponent(String code,String headerEnv) {
        var ctx=environments.resolveForMutation(headerEnv,null); gate.assertReadyForMutation();
        return probe(ctx.environmentId(),clusters.getClusterByCode(ctx.environmentId(),code));
    }
    public ComponentHealthReport probe(Long environmentId,ClusterResponse c) {
        gate.assertReadyForMutation();
        clusters.probeHealthOnly(environmentId,c.getId());
        return cached(clusters.getCluster(environmentId,c.getId()));
    }
    private ComponentHealthReport isolatedProbeFailure(ClusterResponse c) {
        ComponentHealthReport h=cached(c);
        h.setStatus("DOWN");
        h.setMessage("Cluster probe failed");
        h.setCheckedAt(Instant.now());
        return h;
    }
    public List<Map<String,Object>> listRegisteredProviders() {
        return registry.listProviders().stream().map(p->{
            Map<String,Object> m=new LinkedHashMap<>(); m.put("componentType",p.supportedTypeCode());
            m.put("providerClass",p.getClass().getSimpleName()); m.put("supportedOperations",p.supportedOperations()); return m;
        }).toList();
    }
    private ComponentHealthReport cached(ClusterResponse c) {
        var h=c.getLastHealth()==null ? new ComponentHealthReport() : mapper.convertValue(c.getLastHealth(),ComponentHealthReport.class);
        h.setInstanceCode(c.getClusterCode()); h.setComponentType(c.getClusterType()); h.setDisplayName(c.getClusterName());
        h.setVersion(c.getVersion()); h.setStatus(c.getHealthStatus()); h.setPhysicalClusterId(c.getPhysicalClusterId()); h.setCheckedAt(c.getLastCheckedAt());
        registry.getProvider(c.getClusterType()).ifPresent(p->h.setSupportedOperations(p.supportedOperations()));
        return h;
    }
}
