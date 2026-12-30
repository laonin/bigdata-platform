package com.bdp.explorer.cluster;

import java.util.Map;
import java.nio.file.Files;
import java.nio.file.Path;

/** One synthetic target only. No access to an environment database. */
public final class ExplorerClusterRegistry {
    public record Info(String id,int configVersion,String bootstrapServers) {}
    public record ResolvedKafkaExplorerTarget(Info info, Map<String,Object> connectionConfig,
                                                Map<String,Object> secretConfig) {}
    public record HInfo(String id,int configVersion,String zkQuorum,int zkPort) {}
    public record ResolvedHBaseExplorerTarget(HInfo info,Map<String,Object> connectionConfig,
                                             Map<String,Object> secretConfig) {}
    public static final String ENDPOINT="127.0.0.1:19048";
    public static final String ID="k49";
    private final ResolvedKafkaExplorerTarget target;
    public ExplorerClusterRegistry() throws Exception {
        target=new ResolvedKafkaExplorerTarget(new Info(ID,1,ENDPOINT),
            Map.of("bootstrapServers",ENDPOINT,"securityProtocol","SSL"),
            Map.of("truststorePem",Files.readString(Path.of("keys/ca.crt"))));
    }
    public Long currentOrDefaultEnvironmentId(){return 49L;}
    public ResolvedKafkaExplorerTarget resolveKafka(Long env,String id) {
        if (env!=49L || !ID.equals(id)) throw new AssertionError();
        return target;
    }
    public ResolvedKafkaExplorerTarget resolveKafkaForWrite(Long env,String id,String topic) {
        if (!topic.startsWith("qa49-")) throw new AssertionError();
        return resolveKafka(env,id);
    }
}
