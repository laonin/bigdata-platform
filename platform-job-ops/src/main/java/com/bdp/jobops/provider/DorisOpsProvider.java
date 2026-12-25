package com.bdp.jobops.provider;
import com.bdp.common.domain.ComponentType;
import com.bdp.common.spi.ops.*;
import com.bdp.cluster.connectivity.DorisJdbcFactory;
import org.springframework.stereotype.Component;
@Component
public class DorisOpsProvider implements ComponentOpsProvider {
    private final DorisJdbcFactory factory;
    public DorisOpsProvider(DorisJdbcFactory factory) {this.factory=factory;}
    @Override public String supportedTypeCode() {return "DORIS";}
    @Override public ComponentType supportedType() {return ComponentType.DORIS;}
    @Override public ComponentHealthReport checkHealth(ComponentInstanceSpec s) {
        long start=System.currentTimeMillis();var h=ProbeReports.base(s);
        try(var conn=factory.openConnection(s.getInstanceCode(),s.getConfigVersion(),s.getEndpointConfig(),s.getSecretConfig());var st=conn.createStatement()) {
            st.setQueryTimeout(5);
            try(var rs=st.executeQuery("SHOW FRONTENDS")) {
                while(rs.next()) {
                    String id=rs.getString("ClusterId"); if(id!=null && !id.isBlank()) {h.setPhysicalClusterId("doris-cluster-"+id);break;}
                }
            }
            if(h.getPhysicalClusterId()!=null) {h.setStatus("UP");h.setMessage("Authenticated Doris probe succeeded");}
            else h.setMessage("Doris physical identity could not be verified");
        }catch(Exception ex) {h.setMessage("Doris authenticated probe failed");}
        return ProbeReports.finish(h,s,start);
    }
}
