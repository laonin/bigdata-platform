package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.engine.Schedule;
import com.bdp.offline.lineage.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

import static com.bdp.offline.Tasks.*;

/** 離線領域契約。時間戳均為 UTC 毫秒，資料源識別不含可用於連線的秘密。 */
public final class Tasks {
    private Tasks() {}

    public enum QualityRule {
        RETURNED_WARN, RETURNED_BLOCK, AFFECTED_WARN, AFFECTED_BLOCK;
        @com.fasterxml.jackson.annotation.JsonCreator
        public static QualityRule parse(JsonNode input) {
            if (!input.isTextual()) throw new IllegalArgumentException("Expected a named quality rule");
            return QualityRule.valueOf(input.textValue());
        }
        boolean returned() { return this==RETURNED_WARN || this==RETURNED_BLOCK; }
        boolean block() { return this==RETURNED_BLOCK || this==AFFECTED_BLOCK; }
    }

    public record Draft(String name, long folderId, String owner, String type, Long datasourceId, String script,
                        String cron, String zone, int priority, int timeoutSeconds, int maxRetries, int retrySeconds,
                        boolean exponential, int maxParallel, boolean idempotent, Map<String,String> params,
                        String description, String tags, List<Dag.Edge> edges, boolean confirmed,
                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                        QualityRule qualityRule) {
        // Preserve the pre-rule constructor and serialisation for existing drafts and editor trials.
        public Draft(String name, long folderId, String owner, String type, Long datasourceId, String script,
                     String cron, String zone, int priority, int timeoutSeconds, int maxRetries, int retrySeconds,
                     boolean exponential, int maxParallel, boolean idempotent, Map<String,String> params,
                     String description, String tags, List<Dag.Edge> edges, boolean confirmed) {
            this(name,folderId,owner,type,datasourceId,script,cron,zone,priority,timeoutSeconds,maxRetries,retrySeconds,
                    exponential,maxParallel,idempotent,params,description,tags,edges,confirmed,null);
        }

        public Draft {
            params = params == null ? Map.of() : Map.copyOf(params);
            edges = edges == null ? List.of() : List.copyOf(edges);
        }
        @Override public String toString() { return "Draft[redacted]"; }
    }
    public record Edit(String code,long revision,Draft draft) {}
    public record Task(long id,String code,long revision,int publishedNo,String state,Long nextFire,Draft draft,List<Dag.Edge> publishedEdges) {}
    public record Version(int versionNo,Draft snapshot,String digest,String publisher,long publishedAt) {}
    public record Folder(long id,long parentId,String name) {}
    public record FolderMove(Long expectedParentId, Long parentId, Long expectedTargetParentId) {}
    public record Analysis(long id,Draft draft) {}
    public record Preview(Draft draft,long bizTime) {}
    public record Source(long id,String name,String type,String database,String physicalClusterId) {
        Map<String,Object> reference(long env) {
            return Map.of("environmentId",env,"datasourceId",id,"physicalClusterId",physicalClusterId,"database",database);
        }
    }
    static void check(boolean valid,String code) {
        if (!valid) throw new BdpException(code,"請核對任務設定與版本",400);
    }
    static void changed(int count) {
        if (count != 1) throw new BdpException("STALE_REVISION","資料已變更，請重新載入",409);
    }
}
