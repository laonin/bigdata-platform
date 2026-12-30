package com.bdp.cluster.connectivity;
import java.util.Map;

/** Only for type resolution in ExplorerClientCache. */
public final class HBaseConfigurationFactory {
    public interface HBaseAction<T> {}
    public record ClusterConnectionSpec(String id,int version,Map<String,Object> conn,Map<String,Object> secrets) {}
    public <T> T executeWithLease(ClusterConnectionSpec spec,HBaseAction<T> action){throw new AssertionError();}
    public void evictCluster(String id){throw new AssertionError();}
}
