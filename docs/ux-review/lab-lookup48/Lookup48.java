import com.bdp.common.domain.ChangeKind;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.accumulator.AccumulatorState;
import com.bdp.common.spi.lookup.DimensionLookupRegistry;
import com.bdp.common.spi.script.CompiledFeatureScript;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.dto.FeatureDraftRequest;
import com.bdp.feature.service.FeatureScriptGeneratorService;
import com.bdp.flink.accumulator.BuiltInAccumulators;
import com.bdp.flink.accumulator.TimeBucketWindowView;
import com.bdp.flink.lookup.HBaseConnectionPool;
import com.bdp.flink.lookup.HBaseLookupProvider;
import com.bdp.flink.script.GroovySandboxEngine;
import com.bdp.flink.script.UnifiedEventRow;
import java.math.BigDecimal;
import java.net.NetworkInterface;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.apache.hadoop.hbase.NamespaceDescriptor;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.*;
import org.apache.hadoop.hbase.util.Bytes;

public final class Lookup48 {
    static final String CODE = "dim_fx_rate", NS = "lab48", QUAL = "usd_rate";
    static final TableName FX = TableName.valueOf(NS, CODE);
    static final int TTL = 8;
    static final long TS = 1700000000000L;
    static final byte[] CF = Bytes.toBytes("cf");
    static final String PROMPT = "按 user_id 統計近 24 小時交易金額，使用匯率維表折算為 USD";

    static void check(boolean valid, String what) {
        if (!valid) throw new AssertionError(what);
    }

    // FeatureStudioPage usd_lifetime, zhTW feat.presetUsdPrompt.
    static final String PRESET = "基於無幣價財務流水熱關聯 HBase 實時匯率表 dim_fx_rate，按用戶 user_id 與幣種 currency 計算歷史至今 USD 出金總額";

    static FeatureScriptGeneratorService.GeneratedFeatureBundle generate(boolean lifetime) {
        var req = new FeatureDraftRequest();
        req.setPrompt(lifetime ? PRESET : PROMPT);
        req.setEnvironmentId(48L);
        req.setDatasourceId(481L);
        req.setSourceTable("orders48");
        req.setDimensions(lifetime ? List.of("user_id","currency") : List.of("user_id"));
        req.setMetricType("SUM");
        req.setWindowType(lifetime ? "LIFETIME" : "ROLLING");
        if (!lifetime) req.setWindowSizeSeconds(86400L);
        req.setAmountField("amount");
        req.setFeatureCode(lifetime ? "lab48_usd_lifetime" : "lab48_usd_sum");
        req.setFeatureName("合成匯率折算");
        req.setStorageType("HBASE");
        req.setSinkDatasourceId(483L);
        req.setTargetTable("lab48:metrics");
        var meta = new CrossSourceMetadataContext();
        var kafka = new CrossSourceMetadataContext.KafkaSourceSchema();
        kafka.setDatasourceId(481L);
        kafka.setDatasourceCode("orders48_source");
        kafka.setCandidateDimensions(List.of("user_id","currency"));
        kafka.setTableSchemas(Map.of("tableName","orders48"));
        meta.setKafkaSources(List.of(kafka));
        if (lifetime) {
            // Metadata only, no Doris connection, no Python execution or backfill.
            var offline = new CrossSourceMetadataContext.DorisTableSchema();
            offline.setDatasourceId(484L);
            offline.setDatasourceCode("fixture_history");
            offline.setDatabase("lab48");
            offline.setTableName("dwd_orders48");
            meta.setDorisSources(List.of(offline));
        }
        var gen = new FeatureScriptGeneratorService();
        System.out.println("prompt=" + req.getPrompt());
        try {
            gen.generate(req,meta);
            throw new AssertionError("unregistered lookup did not block generation");
        } catch (BdpException e) {
            System.out.println("no registered lookup: " + e.getErrorCode() + " " + e.getHttpStatus());
            check("LOOKUP_DATASOURCE_REQUIRED".equals(e.getErrorCode()) && e.getHttpStatus()==400,"missing lookup");
        }
        var fx = new CrossSourceMetadataContext.HBaseLookupSchema();
        fx.setDatasourceId(482L);
        fx.setDatasourceCode(CODE);
        fx.setTableName(FX.getNameAsString());
        fx.setColumnFamily("cf");
        fx.setQualifiers(List.of(QUAL));
        fx.setOfflineTable("dim_fx_rate");
        fx.setRowKeyRule("currency");
        fx.setCacheTtlSeconds(TTL);
        fx.setVersion(1);
        meta.setHbaseLookups(List.of(fx));
        var bundle = gen.generate(req,meta);
        var summary = bundle.summary();
        check(bundle.lookupDatasourceIds().equals(List.of(482L)) && FX.getNameAsString().equals(summary.getFxTable())
            && QUAL.equals(summary.getFxQualifier()) && "SUM".equals(summary.getMetricType())
            && req.getWindowType().equals(summary.getWindowType()) && bundle.windowSizeSeconds()==(lifetime?0L:86400L)
            && lifetime==summary.isRequiresOfflineBackfill() && req.getDimensions().equals(summary.getDimensions()),"bindings");
        if (lifetime) check("WITHDRAW".equals(summary.getFilterBizType())
            && Long.valueOf(484L).equals(summary.getOfflineDatasourceId()),"preset shape");
        req.setLookupDatasourceIds(List.of(482L));
        check(bundle.groovyScript().equals(gen.generate(req,meta).groovyScript()), "explicit lookup binding");
        System.out.println("generated " + summary.getGenerationMode() + " feature=" + summary.getFeatureCode()
            + " lookup=" + bundle.lookupDatasourceIds() + " physical=" + summary.getFxTable()
            + " cf:" + summary.getFxQualifier() + " automatic+explicit OK");
        return bundle;
    }

    static ResolvedStorageSpecDto spec(int version) {
        return new ResolvedStorageSpecDto(482L, CODE, "HBASE_LOOKUP", "isolated48", "HBASE", version,
            FX.getNameAsString(), Map.of("zkQuorum","127.0.0.1","zkPort",34881,"znodeParent","/lab48",
                "columnFamily","cf","cacheTtlSeconds",TTL,"negativeCacheTtlSeconds",TTL,
                "lookupTimeoutMs",12000,"rpcTimeoutMs",6000,"cacheMaxSize",100), Map.of());
    }

    static UnifiedEventRow event(String currency,String amount) {
        return event(currency,amount,"DEPOSIT");
    }

    static UnifiedEventRow event(String currency,String amount,String kind) {
        var ev = new UnifiedEvent();
        ev.setTableName("orders48");
        ev.setDatasourceId(481L);
        ev.setEventTimeMs(TS);
        ev.setChangeKind(ChangeKind.INSERT);
        ev.setFields(Map.of("user_id","顧客甲","currency",currency,"amount",amount,"biz_type",kind));
        return new UnifiedEventRow(ev);
    }

    static BigDecimal post(CompiledFeatureScript script, AccumulatorState state) {
        long duration = TimeBucketWindowView.resolveBucketDurationMs("ROLLING","SUM",86400L);
        long bucket = TimeBucketWindowView.computeBucketEpoch(TS,duration);
        return script.postCompute(TimeBucketWindowView.build("ROLLING","SUM",86400L,
            BigDecimal.ZERO,Map.of(bucket,state),TS));
    }

    static BigDecimal verify(CompiledFeatureScript script, DimensionLookupRegistry registry,
            String key,String amount,String rate,String expected) {
        var row = event(key,amount);
        check(script.filter(row), "filter " + key);
        var lookup = script.lookup(row,registry);
        var actualRate = (BigDecimal)lookup.get("fx_rate_usd");
        var metric = script.extractMetric(row,lookup);
        var output = post(script,BuiltInAccumulators.applyAdd(null,metric,TS));
        System.out.println("event " + key + " amount=" + amount + " rate=" + actualRate.toPlainString()
            + " metric=" + metric.toPlainString() + " post=" + output.toPlainString());
        check(actualRate.compareTo(new BigDecimal(rate))==0 && metric.equals(new BigDecimal(expected))
            && output.equals(metric),"rate or result " + key);
        return metric;
    }

    static void put(Table t,String key,String rate,String label,long revision) throws Exception {
        t.put(new Put(Bytes.toBytes(key))
            .addColumn(CF,Bytes.toBytes(QUAL),TS+revision,Bytes.toBytes(rate))
            .addColumn(CF,Bytes.toBytes("幣別"),TS+revision,Bytes.toBytes(label)));
        var row = t.get(new Get(Bytes.toBytes(key)));
        String observed = Bytes.toString(row.getValue(CF,Bytes.toBytes(QUAL)));
        check(rate.equals(observed),"direct read");
        System.out.println("direct GET " + key + " cf:usd_rate=" + observed);
    }

    static void preset(GroovySandboxEngine engine,DimensionLookupRegistry registry) {
        var bundle = generate(true);
        try (var script = engine.compile(bundle.summary().getFeatureCode(),1,bundle.groovyScript())) {
            check(!script.filter(event("EUR","12.50","DEPOSIT")), "preset rejects deposit");
            // Each row is a different user_id+currency group. The base comes from memory only.
            for (String[] sample : List.of(new String[]{"EUR","12.50","1.40","17.50000000","117.75000000"},
                    new String[]{"人民幣","100","0.14","14.00000000","114.25000000"},
                    new String[]{"NO_RATE","30","0","0.00000000","100.25000000"})) {
                var row = event(sample[0],sample[1],"WITHDRAW");
                check(script.filter(row),"withdraw accepted");
                var enriched = script.lookup(row,registry);
                var rate = (BigDecimal)enriched.get("fx_rate_usd");
                var delta = script.extractMetric(row,enriched);
                var state = BuiltInAccumulators.applyAdd(null,delta,TS);
                var view = TimeBucketWindowView.build("LIFETIME","SUM",bundle.windowSizeSeconds(),
                    new BigDecimal("100.25"),Map.of(0L,state),TS);
                var total = script.postCompute(view);
                System.out.println("usd_lifetime 顧客甲/" + sample[0] + " WITHDRAW amount=" + sample[1]
                    + " rate=" + rate.toPlainString() + " delta=" + delta.toPlainString()
                    + " base=100.25 total=" + total.toPlainString());
                check(rate.compareTo(new BigDecimal(sample[2]))==0 && delta.equals(new BigDecimal(sample[3]))
                    && total.equals(new BigDecimal(sample[4])),"lifetime result");
            }
            System.out.println("usd_lifetime DEPOSIT rejected, WITHDRAW accepted, synthetic baseline PASS");
        }
    }

    static void run(Table table) throws Exception {
        var bundle = generate(false);
        var engine = new GroovySandboxEngine();
        try (var script = engine.compile(bundle.summary().getFeatureCode(),1,bundle.groovyScript());
             var registry = new DimensionLookupRegistry()) {
            var provider = new HBaseLookupProvider();
            registry.registerProvider(provider);
            provider.registerOrUpdateSpec(spec(1));
            check(provider.supportsTable(CODE),"registered alias");
            check(!script.filter(event("EUR","0")),"reject zero amount");
            verify(script,registry,"USD","3","1","3.00000000");
            verify(script,registry,"usdt","4","1","4.00000000");
            check(provider.getStats(CODE).orElseThrow().remoteFetches()==0,"USD/USDT bypass");
            var cn = verify(script,registry,"人民幣","100","0.14","14.00000000");
            String label = registry.lookupHBaseString(CODE,"人民幣","幣別","");
            check(label.equals("離岸人民幣"),"Chinese qualifier");
            System.out.println("UTF8 幣別=" + label);
            check(table.get(new Get(Bytes.toBytes("ZZZ"))).isEmpty(),"missing row control");
            verify(script,registry,"ZZZ","25","0","0.00000000");
            verify(script,registry,"ZZZ","25","0","0.00000000");
            var eur = verify(script,registry,"eur","12.50","1.20","15.00000000");
            var aggregate = BuiltInAccumulators.applyAdd(null,cn,TS);
            aggregate = BuiltInAccumulators.applyAdd(aggregate,eur,TS);
            var sum = post(script,aggregate);
            check(new BigDecimal("29.00000000").equals(sum),"two-event sum");
            System.out.println("two-event rolling SUM 顧客甲=" + sum.toPlainString());
            var before = provider.getStats(CODE).orElseThrow();
            System.out.println("v1 before change " + before);
            check(before.negativeHits()>=1 && before.remoteFetches()==3 && before.timeoutFallbacks()==0,"warm cache");
            put(table,"EUR","1.32","歐元",2);
            put(table,"ZZZ","0.80","測試幣",2);
            verify(script,registry,"EUR","12.50","1.20","15.00000000");
            verify(script,registry,"ZZZ","25","0","0.00000000");
            var warm = provider.getStats(CODE).orElseThrow();
            System.out.println("immediate v1 " + warm);
            check(warm.remoteFetches()==before.remoteFetches() && warm.negativeHits()>before.negativeHits(),"cached old values");
            Thread.sleep(TTL*1000L+450L);
            verify(script,registry,"EUR","12.50","1.32","16.50000000");
            verify(script,registry,"ZZZ","25","0.80","20.00000000");
            var expired = provider.getStats(CODE).orElseThrow();
            System.out.println("after TTL " + expired);
            check(expired.remoteFetches()==5 && expired.timeoutFallbacks()==0,"expiry");
            put(table,"EUR","1.40","歐元",3);
            provider.registerOrUpdateSpec(spec(2));
            verify(script,registry,"EUR","12.50","1.40","17.50000000");
            var refreshed = provider.getStats(CODE).orElseThrow();
            System.out.println("new config version " + refreshed);
            check(refreshed.version()==2 && refreshed.remoteFetches()==1 && refreshed.timeoutFallbacks()==0,"refresh");
            check(sum.equals(post(script,aggregate)),"previous aggregate unchanged");
            check(table.get(new Get(Bytes.toBytes("NO_RATE"))).isEmpty(),"missing preset row");
            preset(engine,registry);
            var last = provider.getStats(CODE).orElseThrow();
            check(last.timeoutFallbacks()==0,"no timeout");
            System.out.println("final " + last);
            System.out.println("FX generated Groovy 4 stages PASS");
        }
    }

    public static void main(String[] args) throws Exception {
        check(ProcessHandle.current().parent().orElseThrow().pid()==1
            && Files.isDirectory(Path.of("server/zk")) && Files.isDirectory(Path.of("server/data"))
            && NetworkInterface.networkInterfaces().allMatch(n->n.getName().equals("lo")), "requires run.sh");
        try (var pool = new HBaseConnectionPool()) {
            var con = pool.getOrCreate("127.0.0.1",34881,"/lab48",6000);
            try (var admin = con.getAdmin()) {
                var meta = admin.getClusterMetrics();
                System.out.println("client=" + org.apache.hadoop.hbase.util.VersionInfo.getVersion()
                    + " server=" + meta.getHBaseVersion() + " master=" + meta.getMasterName()
                    + " live=" + meta.getLiveServerMetrics().keySet());
                check(meta.getLiveServerMetrics().size()==1 && admin.listTableNames().length==0,"fresh instance");
                admin.createNamespace(NamespaceDescriptor.create(NS).build());
                admin.createTable(TableDescriptorBuilder.newBuilder(FX)
                    .setColumnFamily(ColumnFamilyDescriptorBuilder.of("cf")).build());
                try (var t = con.getTable(FX)) {
                    put(t,"EUR","1.20","歐元",1);
                    put(t,"人民幣","0.14","離岸人民幣",1);
                    run(t);
                } finally {
                    admin.disableTable(FX);
                    admin.deleteTable(FX);
                    admin.deleteNamespace(NS);
                    check(admin.listTableNames().length==0 && Arrays.stream(admin.listNamespaceDescriptors())
                        .noneMatch(n->NS.equals(n.getName())), "teardown");
                    System.out.println("FX table and namespace removed; zero user tables");
                    admin.shutdown();
                }
            }
        }
    }
}
