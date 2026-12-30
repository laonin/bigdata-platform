import com.bdp.common.domain.ChangeKind;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.spi.lookup.DimensionLookupRegistry;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import com.bdp.feature.service.FeatureInspectionService;
import com.bdp.feature.service.FeatureScriptGeneratorService.GeneratedFeatureBundle;
import com.bdp.feature.service.OfflineDatasourceResolver;
import com.bdp.flink.lookup.HBaseLookupProvider;
import com.bdp.flink.routing.CompositeKeyEncoder;
import com.bdp.flink.script.GroovySandboxEngine;
import com.bdp.flink.script.UnifiedEventRow;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.client.Table;
import org.apache.hadoop.hbase.util.Bytes;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Compare one equivalent payment on each side of the cutover. The two values must not be added. */
public final class LookupParity {
    record Example(String name, String currency, String additionalRow) {}
    static final List<Example> CASES = List.of(
        new Example("usd","USD",null), new Example("usdt","usdt",null),
        new Example("eur","EUR",null), new Example("lower","eur",null),
        new Example("missing-rate","AUD",null), new Example("absent",null,null),
        new Example("empty","",null), new Example("whitespace","  ",null),
        new Example("padded"," EUR ",null), new Example("duplicate","EUR","EUR"),
        new Example("case-duplicate","EUR","eur"), new Example("dup-usd","USD","usd")
    );

    static UnifiedEventRow sample(Example e) {
        var ev = new UnifiedEvent();
        ev.setTableName("orders52");
        ev.setDatasourceId(521L);
        ev.setEventTimeMs(Lookup52.TS);
        ev.setChangeKind(ChangeKind.INSERT);
        var fields = new LinkedHashMap<String,Object>();
        fields.put("user_id","顧客甲");
        fields.put("channel","mobile");
        if (e.currency()!=null) fields.put("currency",e.currency());
        fields.put("amount","12.50");
        fields.put("biz_type","WITHDRAW");
        ev.setFields(fields);
        return new UnifiedEventRow(ev);
    }

    static String inspection(GeneratedFeatureBundle b, List<String> dims) throws Exception {
        var mapper=new ObjectMapper();
        var feature=new BdpFeatureMetaEntity();
        feature.setCoreLogicSummary(mapper.writeValueAsString(b.summary()));
        feature.setDimensionsJson(mapper.writeValueAsString(dims));
        feature.setMetricType(b.summary().getMetricType());
        feature.setWindowType("LIFETIME");
        var resolver=mock(OfflineDatasourceResolver.class);
        when(resolver.resolve(feature)).thenReturn(new ResolvedStorageSpecDto(524L,"fixture_history","DORIS",
            "isolated52","DORIS",1,"dwd_orders52",Map.of("database","lab52"),Map.of()));
        var service=new FeatureInspectionService(null,null,null,null,mapper,null,resolver,null,null);
        return service.buildIndependentOfflineRecalcSql(feature,dims,"lab52",Lookup52.TS-1);
    }

    record Amounts(BigDecimal value, String key) {}

    static Amounts offline(String sql, String field, Example e, int copies) throws Exception {
        try (var db = DriverManager.getConnection("jdbc:h2:mem:parity;MODE=MySQL");
             var s = db.createStatement()) {
            s.execute("CREATE DOMAIN IF NOT EXISTS STRING AS VARCHAR");
            s.execute("CREATE SCHEMA lab52");
            s.execute("CREATE TABLE lab52.dwd_orders52(user_id varchar,currency varchar,amount decimal(38,8),biz_type varchar,event_time bigint,channel varchar)");
            s.execute("CREATE TABLE lab52.dim_fx_rate(currency varchar,usd_rate decimal(38,8))");
            s.execute("INSERT INTO lab52.dim_fx_rate VALUES ('EUR',1.20),('USD',1.00)");
            try (var tx=db.prepareStatement("INSERT INTO lab52.dwd_orders52 VALUES ('顧客甲',?,12.50,'WITHDRAW',1699999999998,'mobile')");
                 var extra=db.prepareStatement("INSERT INTO lab52.dim_fx_rate VALUES (?,?)")) {
                tx.setString(1,e.currency());
                for(int i=0;i<copies;i++) tx.executeUpdate();
                if(e.additionalRow()!=null) {
                    extra.setString(1,e.additionalRow());
                    extra.setBigDecimal(2,new BigDecimal(e.currency().equals("USD")?"1.00":"1.20"));
                    extra.executeUpdate();
                }
            }
            try (var rs=s.executeQuery(sql)) {
                if (!rs.next()) return new Amounts(null,null);
                var base=new Amounts(rs.getBigDecimal(field),rs.getString("composite_key"));
                Lookup52.check(!rs.next(),"multiple groups");
                return base;
            }
        }
    }

    static boolean same(BigDecimal a, BigDecimal b) {
        return a==null ? b==null : b!=null && a.compareTo(b)==0;
    }

    // Three implementations can agree and still be wrong. Keep an independent monetary oracle.
    static BigDecimal expected(Example e, List<String> dims) {
        return switch(e.name()) {
            case "usd", "usdt", "dup-usd" -> new BigDecimal("12.50");
            case "absent", "empty", "whitespace" -> dims.contains("currency") ? null : BigDecimal.ZERO;
            case "missing-rate" -> BigDecimal.ZERO;
            case "eur", "lower", "padded", "duplicate", "case-duplicate" -> new BigDecimal("15");
            default -> throw new AssertionError(e);
        };
    }

    static void run(Table t) throws Exception {
        t.put(new Put(Bytes.toBytes("EUR")).addColumn(Lookup52.CF,Bytes.toBytes("usd_rate"),Bytes.toBytes("1.20")));
        int total=0, mismatch=0;
        for (var dims : List.of(List.of("user_id","channel"),List.of("user_id","currency"))) {
            var b=Lookup52.generate(1,List.of("usd_rate"),dims);
            Lookup52.check(dims.equals(b.summary().getDimensions()),"actual dimensions "+b.summary().getDimensions());
            String sql=Lookup52.sql(b.pythonScript());
            String verify=inspection(b,dims);
            try (var registry=new DimensionLookupRegistry();
                 var script=new GroovySandboxEngine().compile(b.summary().getFeatureCode(),1,b.groovyScript())) {
                var provider=new HBaseLookupProvider();
                registry.registerProvider(provider);
                provider.registerOrUpdateSpec(Lookup52.spec(1));
                for (var e:CASES) {
                    var row=sample(e);
                    var key=CompositeKeyEncoder.encode(1L,dims,row.getFields());
                    var delta=key!=null && script.filter(row)?script.extractMetric(row,script.lookup(row,registry)):null;
                    var base=offline(sql,"base_val",e,1);
                    var recalculated=offline(verify,"expected_val",e,1);
                    var expectedKey=delta==null?null:key.compositeKey();
                    boolean keys=java.util.Objects.equals(expectedKey,base.key()) &&
                        java.util.Objects.equals(expectedKey,recalculated.key());
                    boolean equal=same(delta,base.value()) && same(delta,recalculated.value()) && keys;
                    if(!equal) mismatch++;
                    total++;
                    System.out.printf("group=%s example=%s stream=%s historical=%s check=%s key=%s %s%n",
                        dims.get(1),e.name(),delta,base.value(),recalculated.value(),keys,equal?"SAME":"DIFF");
                    if(e.name().equals("eur")) Lookup52.check(equal && delta.compareTo(new BigDecimal("15"))==0,"positive control");
                    if(Boolean.getBoolean("lab.enforce")) {
                        Lookup52.check(same(delta,expected(e,dims)),dims+" "+e.name()+" unexpected amount "+delta);
                    }
                    if(e.name().equals("duplicate")) {
                        var twice=offline(sql,"base_val",e,2);
                        var inspected=offline(verify,"expected_val",e,2);
                        System.out.printf("two payments %s expected=30 historical=%s check=%s%n",dims.get(1),twice.value(),inspected.value());
                        if(Boolean.getBoolean("lab.enforce")) {
                            Lookup52.check(same(twice.value(),new BigDecimal("30")) &&
                                same(inspected.value(),new BigDecimal("30")),"preserve both real payments");
                        }
                    }
                }
                var stats=provider.getStats(Lookup52.CODE).orElseThrow();
                Lookup52.check(stats.remoteFetches()>=2 && stats.timeoutFallbacks()==0,"expected real lookup");
            }
        }
        System.out.printf("examples=%d differences=%d%n",total,mismatch);
        if(Boolean.getBoolean("lab.enforce")) Lookup52.check(total==24 && mismatch==0,"FX parity");
    }
    public static void main(String[] args) throws Exception {
        if (List.of(args).equals(List.of("--export"))) {
            for (var metric : List.of("SUM","COUNT")) {
              for (var dims : List.of(List.of("user_id"),List.of("user_id","channel"),List.of("user_id","currency"))) {
                var b=Lookup52.generate(1,List.of("usd_rate"),dims,metric);
                Lookup52.check(metric.equals(b.summary().getMetricType()),"requested metric");
                System.out.println("FX56 "+new ObjectMapper().writeValueAsString(Map.of(
                    "metric",metric,"dims",dims,"base",Lookup52.sql(b.pythonScript()),"audit",inspection(b,dims))));
              }
            }
            return;
        }
        Lookup52.isolated(LookupParity::run);
    }
}
