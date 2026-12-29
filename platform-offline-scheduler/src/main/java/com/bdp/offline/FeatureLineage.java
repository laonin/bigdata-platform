package com.bdp.offline;

import com.bdp.common.domain.HBaseTableName;
import com.bdp.offline.lineage.TableId;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * 唯讀特徵關聯 Adapter。只依平臺資料源與已發佈表座標比對，不載入 Flink 執行碼、
 * 特徵腳本或任何機密欄位。相同表名但不同實體叢集、環境或命名空間不能相連。
 */
@Service
public class FeatureLineage {
    private final TaskStore store;
    private final JdbcTemplate db;

    public FeatureLineage(TaskStore store) {
        this.store = store;
        this.db = store.db;
    }

    /** BASELINE_TARGET 表示綁定基線目標，HBASE_DIMENSION 表示即時查維。不可據此推斷已成功入庫。 */
    public record Link(TableId output, long datasourceId, String relation, long featureId,
                       String featureCode, Long jobId, List<Long> consumers) {}

    private record Binding(long datasourceId, TableId output) {}

    /**
     * 以已查驗的實體資料源匹配當前版本輸出，同時列出該表的下游離線消費者。
     * @param env 控制面環境
     * @param taskId 離線生產任務
     * @return 每個已綁定特徵的關聯，未知來源不猜測
     */
    @Transactional(readOnly = true)
    public List<Link> links(long env, long taskId) {
        Tasks.Task task = store.task(env, taskId);
        if (task.publishedNo() == 0) return List.of();
        Set<String> published = new HashSet<>(db.queryForList("""
                SELECT fqn FROM bdp_offline_task_lineage WHERE task_id=? AND version_no=? AND direction='OUTPUT'
                """, String.class, taskId, task.publishedNo()));
        if (published.isEmpty()) return List.of();
        Map<Long,TableId> matched = new HashMap<>();
        for (Binding binding : bindings(env)) {
            if (binding.output != null && published.contains(binding.output.fqn())) {
                matched.put(binding.datasourceId, binding.output);
            }
        }
        if (matched.isEmpty()) return List.of();

        Map<TableId, List<Long>> readers = new HashMap<>();
        List<Link> result = new ArrayList<>();
        db.query("""
                SELECT f.id,f.feature_code,f.sink_datasource_id,f.lookup_datasource_ids,j.id
                FROM bdp_feature_meta f LEFT JOIN bdp_compute_job j
                    ON j.id=f.job_id AND j.environment_id=f.environment_id
                WHERE f.environment_id=? ORDER BY f.id
                """, (org.springframework.jdbc.core.RowCallbackHandler) r -> {
            Map<Long,String> roles = new LinkedHashMap<>();
            Long sink = r.getObject(3, Long.class);
            if (sink != null) roles.put(sink, "BASELINE_TARGET");
            String lookups = r.getString(4);
            if (lookups != null && !lookups.isBlank()) {
                for (Long lookup : store.decode(lookups, Long[].class)) roles.put(lookup, "HBASE_DIMENSION");
            }
            for (var entry : roles.entrySet()) {
                TableId output = matched.get(entry.getKey());
                if (output == null) continue;
                List<Long> consumers = readers.computeIfAbsent(output, key -> consumers(env, taskId, key));
                result.add(new Link(output, entry.getKey(), entry.getValue(), r.getLong(1), r.getString(2),
                        r.getObject(5, Long.class), consumers));
            }
        }, env);
        return List.copyOf(result);
    }

    private List<Binding> bindings(long env) {
        return db.query("""
                SELECT d.id,d.table_name,d.connection_config,c.physical_cluster_id,c.cluster_type
                FROM bdp_datasource d JOIN bdp_cluster c ON d.cluster_id=c.id AND d.environment_id=c.environment_id
                WHERE d.environment_id=? AND d.physical_verified=1 AND d.status='ACTIVE' AND c.status='ACTIVE'
                  AND c.physical_cluster_id IS NOT NULL AND d.table_name IS NOT NULL
                  AND c.cluster_type IN ('DORIS','HBASE')
                """, (r, i) -> {
            String table = r.getString(2);
            String cluster = r.getString(4);
            if (table.isBlank() || cluster.isBlank()) return new Binding(r.getLong(1), null);
            String database;
            if ("HBASE".equals(r.getString(5))) {
                HBaseTableName name = HBaseTableName.parse(null, table);
                database = name.namespace();
                table = name.qualifier();
            } else {
                database = store.decode(r.getString(3), JsonNode.class).path("database").asText("");
            }
            return new Binding(r.getLong(1), database.isBlank() ? null :
                    new TableId(Long.toString(env), cluster, database, table));
        }, env);
    }

    private List<Long> consumers(long env, long taskId, TableId output) {
        return db.query("""
                SELECT t.id,l.fqn FROM bdp_offline_task_lineage l JOIN bdp_offline_task t
                  ON l.task_id=t.id AND l.version_no=t.published_no
                WHERE l.fqn_hash=? AND l.direction='INPUT' AND t.environment_id=? AND t.id<>?
                  AND t.state<>'DELETED' AND t.published_no>0 ORDER BY t.id
                """, (r, i) -> output.fqn().equals(r.getString(2)) ? r.getLong(1) : null,
                output.hash(), env, taskId).stream().filter(Objects::nonNull).toList();
    }
}
