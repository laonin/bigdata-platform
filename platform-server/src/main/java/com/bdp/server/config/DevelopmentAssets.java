package com.bdp.server.config;

import com.bdp.offline.SourceCatalog;
import com.bdp.server.security.PermissionPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** 僅投影開發所需座標。結果庫和非離線資產只保留識別碼以偵測映射衝突。 */
@Component
public class DevelopmentAssets implements SourceCatalog.Assets {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final PermissionPolicy policy;

    public DevelopmentAssets(JdbcTemplate db, ObjectMapper mapper, PermissionPolicy policy) {
        this.db=db;
        this.mapper=mapper;
        this.policy=policy;
    }

    @Override
    public boolean readable(long env) {
        return policy.current(Long.toString(env)).contains("datasources:datasource:view");
    }

    @Override
    public List<SourceCatalog.Asset> read(long env) {
        return db.query("""
            SELECT d.id,d.datasource_code,d.datasource_type,d.status,d.physical_verified,d.connection_config,
                   c.cluster_type,c.status AS cluster_status,c.physical_cluster_id,c.cluster_code
              FROM bdp_datasource d LEFT JOIN bdp_cluster c ON c.id=d.cluster_id AND c.environment_id=d.environment_id
             WHERE d.environment_id=? ORDER BY d.id
            """,(r,n)->{
            String engine=switch(r.getString("datasource_type")){
                case "DORIS" -> "DORIS_SQL";
                case "STARROCKS" -> "STARROCKS_SQL";
                case "HIVE" -> "HIVE_SQL";
                default -> "";
            };
            String database="";
            if(!engine.isEmpty()) {
                try {
                    var value=mapper.readTree(r.getString("connection_config")).path("database");
                    if(value.isTextual()) database=value.textValue();
                } catch (Exception malformed) { /* 損壞的舊配置一律視為未驗證。 */ }
            }
            String physical=r.getString("physical_cluster_id");
            boolean verified=r.getBoolean("physical_verified") && "ACTIVE".equals(r.getString("status"))
                    && "ACTIVE".equals(r.getString("cluster_status"))
                    && r.getString("datasource_type").equals(r.getString("cluster_type"))
                    && physical!=null && !physical.isBlank() && database.matches("[A-Za-z0-9_]+");
            return new SourceCatalog.Asset(r.getLong("id"),r.getString("datasource_code"),engine,database,
                    physical,r.getString("cluster_code"),verified);
        },env);
    }
}
