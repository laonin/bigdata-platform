package com.bdp.jobops.service;

import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.dto.ClusterResponse;
import com.bdp.cluster.service.*;
import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.ops.*;
import com.bdp.jobops.repository.BdpComponentInstanceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class ComponentOpsService {
    private final BdpComponentInstanceRepository legacy;
    private final ComponentOpsRegistry registry;
    private final ObjectMapper mapper;
    private final ClusterService clusters;
    private final EnvironmentContextResolver environments;
    private final MaintenanceGateService gate;
    public ComponentOpsService(BdpComponentInstanceRepository legacy, ComponentOpsRegistry registry, ObjectMapper mapper,
            ClusterService clusters, EnvironmentContextResolver environments, MaintenanceGateService gate) {
        this.legacy=legacy; this.registry=registry; this.mapper=mapper; this.clusters=clusters; this.environments=environments; this.gate=gate;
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
        return clusters.listClusters(ctx.environmentId(),null).stream().map(c->probe(ctx.environmentId(),c)).toList();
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
