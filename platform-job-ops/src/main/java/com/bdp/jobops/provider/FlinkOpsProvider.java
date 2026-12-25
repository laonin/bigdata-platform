package com.bdp.jobops.provider;
import com.bdp.common.domain.ComponentType;
import com.bdp.common.spi.ops.*;
import com.bdp.cluster.connectivity.FlinkEndpointResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import java.net.http.HttpResponse;
import java.util.*;
@Component
public class FlinkOpsProvider implements ComponentOpsProvider {
    private final FlinkEndpointResolver resolver; private final ObjectMapper mapper;
    public FlinkOpsProvider(FlinkEndpointResolver resolver,ObjectMapper mapper) {this.resolver=resolver;this.mapper=mapper;}
    @Override public String supportedTypeCode() {return "FLINK";}
    @Override public ComponentType supportedType() {return ComponentType.FLINK;}
    @Override public ComponentHealthReport checkHealth(ComponentInstanceSpec s) {
        long start=System.currentTimeMillis();var h=ProbeReports.base(s);
        try {
            var e=resolver.resolve(s.getInstanceCode(),s.getConfigVersion(),s.getEndpointConfig(),s.getSecretConfig());
            var response=resolver.buildHttpClient(s.getEndpointConfig(),s.getSecretConfig()).send(resolver.newRequestBuilder(e,s.getSecretConfig(),"/overview").GET().build(),HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()==200) {
                var json=mapper.readTree(response.body());h.setVersion(json.path("flink-version").asText());
                var uri=java.net.URI.create(e.restUrl());
                String endpointIdentity=uri.getScheme()+"://"+uri.getHost()+(uri.getPort()<0?"":":"+uri.getPort());
                h.setPhysicalClusterId(json.hasNonNull("cluster-id") ? json.get("cluster-id").asText() : "flink-rest-"+endpointIdentity);
                h.setMetrics(Map.of("taskManagers",json.path("taskmanagers").asInt(),"slotsTotal",json.path("slots-total").asInt()));
                h.setStatus("UP");h.setMessage("Authenticated Flink probe succeeded");
            } else h.setMessage("Flink probe returned HTTP "+response.statusCode());
        }catch(Exception ex) {h.setMessage("Flink authenticated probe failed");}
        return ProbeReports.finish(h,s,start);
    }
}
