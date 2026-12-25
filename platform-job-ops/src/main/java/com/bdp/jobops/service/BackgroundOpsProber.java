package com.bdp.jobops.service;
import com.bdp.cluster.service.*;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
@Component
@ConditionalOnProperty(name="bdp.ops.background-probe.enabled",havingValue="true",matchIfMissing=false)
public class BackgroundOpsProber {
    private final ClusterService clusters; private final MaintenanceGateService gate; private final ComponentOpsService ops;
    public BackgroundOpsProber(ClusterService clusters, MaintenanceGateService gate, ComponentOpsService ops) {this.clusters=clusters;this.gate=gate;this.ops=ops;}
    @Scheduled(fixedDelayString="${bdp.ops.background-probe.delay-ms:60000}")
    public void probe() {
        if(gate.isLocked()) return;
        for(var c:clusters.listAllClusters()) {
            if(gate.isLocked()) return;
            try {ops.probe(c.getEnvironmentId(),c);} catch(RuntimeException ignored) { /* Isolate each cluster; never log credentials. */ }
        }
    }
}
