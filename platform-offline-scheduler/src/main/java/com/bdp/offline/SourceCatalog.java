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

    /** Additional, explicitly registered limits for connections with single-database grants. */
    public record DatabaseLimit(long environment,long id,String type,String database) {}
    private Set<DatabaseLimit> editorDatabaseLimits=Set.of();
    public void setEditorDatabaseLimits(List<DatabaseLimit> limits) { editorDatabaseLimits=Set.copyOf(limits); }
    boolean editorDatabaseOnly(long env,Source source) {
        return editorDatabaseLimits.contains(new DatabaseLimit(env,source.id(),source.type(),source.database()));
    }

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

    public record Asset(long id,String name,String type,String database,String physical,String cluster,boolean verified) {}
    public interface Assets {
        boolean readable(long environment);
        List<Asset> read(long environment);
    }
    public record Option(long id,String name,String type,String database,String physicalClusterId,
                         String cluster,String availability) {
        Source source() {return new Source(id,name,type,database,physicalClusterId);}
    }

    private Assets assets;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void attach(Assets assets) { this.assets=assets; }

    /** 按環境合併。未授權時不能藉靜態映射看到同 ID 的平台資產。 */
    List<Option> options(long env,boolean allowed) {
        Map<Long,Source> registered=new LinkedHashMap<>();
        for (var source:list(env)) registered.put(source.id(),source);
        List<Option> result=new ArrayList<>();
        if(assets!=null) for(var a:assets.read(env)) {
            Source mapping=registered.remove(a.id());
            if(!allowed || a.type().isBlank()) continue;
            String status=!a.verified() ? "UNVERIFIED" : mapping==null ? "UNMAPPED" :
                    a.type().equals(mapping.type()) && a.database().equals(mapping.database())
                    && a.physical().equals(mapping.physicalClusterId()) ? "MAPPED" : "CONFLICT";
            result.add(new Option(a.id(),a.name(),a.type(),a.database(),a.physical(),a.cluster(),status));
        }
        for(var s:registered.values())
            result.add(new Option(s.id(),s.name(),s.type(),s.database(),s.physicalClusterId(),null,"MAPPED"));
        return result;
    }

    List<Option> visible(long env) {
        return options(env,assets==null || assets.readable(env));
    }

    Source resolve(long env,Draft draft) {
        return select(env,draft,false);
    }

    Source execution(long env,Draft draft) {
        return select(env,draft,true);
    }

    private Source select(long env,Draft draft,boolean dispatch) {
        check(draft!=null && draft.type()!=null,"INVALID_TASK");
        if (draft.datasourceId()==null && Set.of("PYTHON","SHELL").contains(draft.type()))
            return new Source(0,"script",draft.type(),"default","script");
        if(draft.datasourceId()==null) throw new BdpException("SOURCE_REQUIRED","請選擇資料源",400);
        var option=(dispatch?options(env,true):visible(env)).stream()
                .filter(s -> Objects.equals(s.id(),draft.datasourceId()) && s.type().equals(draft.type())).findFirst()
                .orElseThrow(()->new BdpException("INVALID_SOURCE","資料源不存在或不屬於此環境",403));
        check(!"CONFLICT".equals(option.availability()),"SOURCE_CONFLICT");
        check(!"UNVERIFIED".equals(option.availability()),"SOURCE_NOT_VERIFIED");
        if(dispatch) check("MAPPED".equals(option.availability()),"SOURCE_UNMAPPED");
        fence(option.source());
        return option.source();
    }

    void probe(long env,Draft draft) {
        resolve(env,draft);
        var source=execution(env,draft);
        if (source.id()==0 || "PYTHON".equals(source.type())) return;
        var result=gateway.getObject().call(Map.of("action","probe","type",source.type(),
                "datasource",source.reference(env)));
        check("SUCCESS".equals(result.path("status").asText()),"SOURCE_NOT_VERIFIED");
    }
}
