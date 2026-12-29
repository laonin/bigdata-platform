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

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.beans.factory.ObjectProvider;

/** 控制面只持有白名單座標。連線資訊留在隔離 Worker，不能由任務或 UI 提供。 */
@Service
@ConfigurationProperties(prefix="bdp.scheduler")
public class SourceCatalog {
    private final JdbcTemplate db;
    private final ObjectProvider<WorkerGateway> gateway;
    private Map<Long,List<Source>> sources = Map.of();

    public SourceCatalog(JdbcTemplate db,ObjectProvider<WorkerGateway> gateway) {
        this.db=db;
        this.gateway=gateway;
    }

    /** 載入按環境註冊的 SQL 來源。MySQL 不允許與控制面共用實體或庫名。 */
    public void setSources(Map<Long,List<Source>> configured) {
        configured.forEach((env,items)->{
            Set<Long> ids=new HashSet<>();
            for (var item : items) {
                check(env>0 && item.id()>0 && ids.add(item.id()) && item.name()!=null &&
                        item.physicalClusterId()!=null && !item.physicalClusterId().isBlank() &&
                        item.database()!=null && item.database().matches("[A-Za-z0-9_]+") &&
                        Set.of("MYSQL_SQL","STARROCKS_SQL","DORIS_SQL","HIVE_SQL","PYTHON").contains(item.type()),
                        "INVALID_SOURCE");
                fence(item);
            }
        });
        sources=Map.copyOf(configured);
    }

    // 直接詢問已連線的元數據庫，別名、代理及同主機多實例均不能只靠 host 判斷。
    private void fence(Source item) {
        if (!"MYSQL_SQL".equals(item.type())) return;
        boolean isolated;
        try {
            var target = UUID.fromString(item.physicalClusterId());
            isolated=Boolean.TRUE.equals(db.queryForObject("select @@server_uuid,database()", (rs,i)->
                    !target.equals(UUID.fromString(rs.getString(1))) && rs.getString(2)!=null &&
                            !rs.getString(2).equalsIgnoreCase(item.database())));
        } catch (RuntimeException unavailable) {
            isolated=false; // 無法確認實體身份時保守拒絕，禁止將 JDBC 診斷交給使用者。
        }
        if (!isolated) throw new BdpException("CONTROL_PLANE_DB_FORBIDDEN","無法確認資料庫隔離",403);
    }

    List<Source> list(long env) {
        return sources.getOrDefault(env,List.of());
    }

    Source resolve(long env,Draft draft) {
        if (draft.datasourceId()==null && Set.of("PYTHON","SHELL").contains(draft.type()))
            return new Source(0,"script",draft.type(),"default","script");
        Source source=list(env).stream().filter(s -> Objects.equals(s.id(),draft.datasourceId()) &&
                s.type().equals(draft.type())).findFirst()
                .orElseThrow(()->new BdpException("INVALID_SOURCE","資料源不存在或不屬於此環境",403));
        fence(source);
        return source;
    }

    void probe(long env,Draft draft) {
        var source=resolve(env,draft);
        if (source.id()==0 || "PYTHON".equals(source.type())) return;
        var result=gateway.getObject().call(Map.of("action","probe","type",source.type(),
                "datasource",source.reference(env)));
        check("SUCCESS".equals(result.path("status").asText()),"SOURCE_NOT_VERIFIED");
    }
}
