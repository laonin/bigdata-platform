package com.bdp.jobops.provider;
import com.bdp.common.domain.ComponentType;
import com.bdp.common.security.*;
import com.bdp.common.spi.ops.*;
import org.apache.kafka.clients.admin.AdminClient;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.concurrent.TimeUnit;
@Component
public class KafkaOpsProvider implements ComponentOpsProvider {
    private final KeytabMaterializer files;
    public KafkaOpsProvider(KeytabMaterializer files) {this.files=files;}
    @Override public String supportedTypeCode() {return "KAFKA";}
    @Override public ComponentType supportedType() {return ComponentType.KAFKA;}
    @Override public ComponentHealthReport checkHealth(ComponentInstanceSpec s) {
        long start=System.currentTimeMillis(); var h=ProbeReports.base(s);
        try(var cfg=KafkaClientPropertiesFactory.buildConfig(s.getEndpointConfig(),s.getSecretConfig(),files,s.getInstanceCode(),s.getConfigVersion())) {
            Properties p=new Properties();p.putAll(cfg.getProperties());p.put("default.api.timeout.ms","5000");p.put("request.timeout.ms","3000");
            try(var admin=AdminClient.create(p)) {
                var cluster=admin.describeCluster(); h.setPhysicalClusterId(cluster.clusterId().get(5,TimeUnit.SECONDS));
                h.setMetrics(Map.of("brokerCount",cluster.nodes().get(5,TimeUnit.SECONDS).size())); h.setStatus("UP");h.setMessage("Authenticated Kafka probe succeeded");
            }
        } catch(Exception ex) {h.setMessage("Kafka authenticated probe failed");}
        return ProbeReports.finish(h,s,start);
    }
}
