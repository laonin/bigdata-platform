package com.bdp.jobops.provider;
import com.bdp.common.domain.ComponentType;
import com.bdp.common.spi.ops.*;
import com.bdp.cluster.connectivity.HBaseConfigurationFactory;
import org.springframework.stereotype.Component;
import java.util.*;
@Component
public class HBaseOpsProvider implements ComponentOpsProvider {
    private final HBaseConfigurationFactory factory;
    public HBaseOpsProvider(HBaseConfigurationFactory factory) {this.factory=factory;}
    @Override public String supportedTypeCode() {return "HBASE";}
    @Override public ComponentType supportedType() {return ComponentType.HBASE;}
    @Override public ComponentHealthReport checkHealth(ComponentInstanceSpec s) {
        long start=System.currentTimeMillis();var h=ProbeReports.base(s);
        try {
            factory.executeWithLease(new HBaseConfigurationFactory.ClusterConnectionSpec(s.getInstanceCode(),s.getConfigVersion(),s.getEndpointConfig(),s.getSecretConfig()),(conn,conf)->{
                try(var admin=conn.getAdmin()) {
                    var m=admin.getClusterMetrics(); h.setPhysicalClusterId(m.getClusterId());h.setVersion(m.getHBaseVersion());
                    h.setMetrics(Map.of("liveRegionServers",m.getLiveServerMetrics().size()));h.setStatus("UP");h.setMessage("Authenticated HBase probe succeeded"); return null;
                }
            });
        }catch(Exception ex) {h.setMessage("HBase authenticated probe failed");}
        return ProbeReports.finish(h,s,start);
    }
}
