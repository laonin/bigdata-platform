import com.bdp.common.domain.ChangeKind;
import com.bdp.common.exception.BdpException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.spi.lookup.DimensionLookupRegistry;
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

import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.service.CrossSourceMetadataRetriever;
import com.bdp.feature.service.FeatureEnvironmentSupport;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class Lookup52 {
    static final boolean FIXED = Boolean.getBoolean("lab.fixed");
    static final String CODE = "dim_fx_rate", NS = "lab52", QUAL = "usd_rate";
    static final TableName FX = TableName.valueOf(NS, CODE);
    static final int TTL = 8;
    static final long TS = 1700000000000L;
    static final byte[] CF = Bytes.toBytes("cf");

    static void check(boolean valid, String what) {
        if (!valid) throw new AssertionError(what);
    }

    // FeatureStudioPage usd_lifetime, zhTW feat.presetUsdPrompt.
    static final String PRESET = "基於無幣價財務流水熱關聯 HBase 實時匯率表 dim_fx_rate，按用戶 user_id 與幣種 currency 計算歷史至今 USD 出金總額";

    static ResolvedStorageSpecDto spec(int version) {
        return new ResolvedStorageSpecDto(522L, CODE, "HBASE_LOOKUP", "isolated52", "HBASE", version,
            FX.getNameAsString(), Map.of("zkQuorum","127.0.0.1","zkPort",35281,"znodeParent","/lab52",
                "columnFamily","cf","cacheTtlSeconds",TTL,"negativeCacheTtlSeconds",TTL,
                "lookupTimeoutMs",12000,"rpcTimeoutMs",6000,"cacheMaxSize",100), Map.of());
    }

    static UnifiedEventRow event(String currency,String amount,String kind) {
        var ev = new UnifiedEvent();
        ev.setTableName("orders52");
        ev.setDatasourceId(521L);
        ev.setEventTimeMs(TS);
        ev.setChangeKind(ChangeKind.INSERT);
        ev.setFields(Map.of("user_id","顧客甲","currency",currency,"amount",amount,"biz_type",kind));
        return new UnifiedEventRow(ev);
    }


    static DatasourceResponse asset(long id, DatasourceType type, String code, String table) {
        var ds = new DatasourceResponse();
        ds.setId(id);
        ds.setDatasourceType(type);
        ds.setEnvironmentId(52L);
        ds.setDatasourceName(code);
        ds.setDatasourceCode(code);
        ds.setTableName(table);
        ds.setStatus("ACTIVE");
        ds.setPhysicalVerified(true);
        return ds;
    }

    static void requireSelection(Runnable generation) {
        try {
            generation.run();
            throw new AssertionError("implicit multi-column lookup accepted");
        } catch (BdpException e) {
            check(e.getHttpStatus()==400 && "FX_QUALIFIER_REQUIRED".equals(e.getErrorCode()), e.toString());
        }
    }

    static FeatureScriptGeneratorService.GeneratedFeatureBundle generate(int n, List<String> columns) throws Exception {
        return generate(n, columns, List.of("user_id","currency"));
    }

    static FeatureScriptGeneratorService.GeneratedFeatureBundle generate(int n, List<String> columns, List<String> dims) throws Exception {
        return generate(n,columns,dims,"SUM");
    }

    static FeatureScriptGeneratorService.GeneratedFeatureBundle generate(int n, List<String> columns, List<String> dims, String metric) throws Exception {
        var kafka = asset(521L, DatasourceType.KAFKA, "orders52_source", "orders52");
        kafka.setCandidateDimensions(dims.contains("channel") ? List.of("user_id","currency","channel") : List.of("user_id","currency"));
        kafka.setSchemaMetadata(Map.of("tableName","orders52"));
        var history = asset(524L, DatasourceType.DORIS, "fixture_history", "dwd_orders52");
        history.setConnectionConfig(Map.of("database","lab52"));
        var fx = asset(522L, DatasourceType.HBASE_LOOKUP, CODE, FX.getNameAsString());
        fx.setVersion(n);
        fx.setSchemaMetadata(Map.of("qualifiers",columns,"rowKeyRule","currency"));
        fx.setStorageBinding(Map.of("offlineTable",CODE));
        var env = mock(FeatureEnvironmentSupport.class);
        var catalog = mock(DatasourceService.class);
        when(env.id()).thenReturn(52L);
        when(catalog.requireActiveVerifiedDatasource(52L,522L)).thenReturn(spec(n));
        when(catalog.list(52L,null)).thenReturn(List.of(kafka,history,fx));
        var meta = new CrossSourceMetadataRetriever(catalog,env).retrieve(PRESET,null,List.of(522L));
        var lookup = meta.getHbaseLookups().get(0);
        check(columns.equals(lookup.getQualifiers()),"metadata order");
        var req = new FeatureDraftRequest();
        req.setPrompt(PRESET);
        req.setEnvironmentId(52L);
        req.setDatasourceId(521L);
        req.setSourceTable("orders52");
        req.setDimensions(dims);
        req.setMetricType(metric);
        req.setWindowType("LIFETIME");
        req.setAmountField("amount");
        req.setFeatureCode("lab52_usd_lifetime");
        req.setFeatureName("合成匯率折算");
        req.setStorageType("HBASE");
        req.setSinkDatasourceId(523L);
        req.setTargetTable("lab52:metrics");
        req.setLookupDatasourceIds(List.of(522L));
        var gen = new FeatureScriptGeneratorService();
        boolean ambiguous = FIXED && columns.size()>1;
        if (ambiguous) {
            requireSelection(() -> gen.generate(req,meta));
            req.setPrompt(PRESET + "，請指定 usd_rate 作為匯率欄位");
            requireSelection(() -> gen.generate(req,meta));
            req.setPrompt(PRESET);
            new ObjectMapper().readerForUpdating(req).readValue("{\"fxQualifier\":\"usd_rate\"}");
        }
        var bundle = gen.generate(req,meta);
        var summary = bundle.summary();
        check(summary.isRequiresOfflineBackfill() && "WITHDRAW".equals(summary.getFilterBizType())
            && bundle.lookupDatasourceIds().equals(List.of(522L)) && FX.getNameAsString().equals(summary.getFxTable())
            && Long.valueOf(524L).equals(summary.getOfflineDatasourceId()),"binding");
        req.setPrompt(PRESET + "，請指定 usd_rate 作為匯率欄位");
        var named = gen.generate(req,meta);
        var intent = new StructuredFeatureIntent();
        intent.setSourceTable("orders52");
        intent.setDimensions(req.getDimensions());
        intent.setMetricType(metric);
        intent.setWindowType("LIFETIME");
        intent.setAmountField("amount");
        intent.setFilterBizType("WITHDRAW");
        intent.setUseFxConversion(true);
        intent.setFxLookupCode(CODE);
        intent.setTargetCurrency("USD");
        intent.setStorageType("HBASE");
        intent.setSinkDatasourceId(523L);
        intent.setTargetTable("lab52:metrics");
        java.util.function.Supplier<FeatureScriptGeneratorService.GeneratedFeatureBundle> ai =
            () -> gen.compileFromStructuredIntent(intent,meta,meta.getKafkaSources().get(0),lookup,
            new FeatureScriptGeneratorService.AiTraceabilityMeta("fixture","local","52","fixture",1));
        if (ambiguous) requireSelection(ai::get);
        var structured = ambiguous ? null : ai.get();
        System.out.println("case=" + n + " qualifiers=" + columns + " manual=" + summary.getFxQualifier()
            + " named=" + named.summary().getFxQualifier() + " structured=" + (ambiguous ? "FX_QUALIFIER_REQUIRED" : structured.summary().getFxQualifier())
            + (ambiguous ? " omitted+promptOnly=400/FX_QUALIFIER_REQUIRED" : "")
            + " formula=" + summary.getFormulaDescription());
        String q = FIXED ? QUAL : columns.get(0);
        for (var b : ambiguous ? List.of(bundle,named) : List.of(bundle,named,structured)) {
            check(q.equals(b.summary().getFxQualifier())
                && b.groovyScript().contains("lookupHBaseDecimal('dim_fx_rate', currency, '" + q + "', BigDecimal.ZERO)")
                && b.pythonScript().contains("\"fx_qualifier\": \"" + q + "\"")
                && b.pythonScript().contains("CAST(fx." + q + " AS DECIMAL(38, 8))"),"R52 generation");
        }
        return bundle;
    }

    // Run only the freshly generated, synthetic script in the lab namespace.
    static String python(String source) throws Exception {
        var p = new ProcessBuilder("python3","-I","-B","-").redirectErrorStream(true).start();
        try (var input = p.getOutputStream()) {
            input.write(source.getBytes(UTF_8));
        }
        String out = new String(p.getInputStream().readAllBytes(),UTF_8).strip();
        check(p.waitFor()==0,out);
        return out;
    }

    static String sql(String script) throws Exception {
        String query = python(script + "\nt0=" + (TS-1) + "\n" + """
            preview = execute_and_write_target(None, t0, dry_run=True)
            assert preview['backfill_status'] == 'DRY_RUN_COMPLETED' and preview['rows_written'] == 0
            assert preview['sql'] == build_baseline_sql(t0)
            print(preview['sql'])
            """);
        check(query.startsWith("SELECT") && !query.contains(";"),query);
        return query;
    }

    // Replay the actual SELECT row through the generated Python row formatter. Never attach a sink.
    static BigDecimal baseline(String query, String script) throws Exception {
        try (var db = java.sql.DriverManager.getConnection("jdbc:h2:mem:lab52;MODE=MySQL");
             var s = db.createStatement()) {
            s.execute("CREATE DOMAIN IF NOT EXISTS STRING AS VARCHAR");
            s.execute("CREATE SCHEMA lab52");
            s.execute("CREATE TABLE lab52.dwd_orders52(user_id varchar,currency varchar,amount decimal(38,8),biz_type varchar,event_time bigint)");
            s.execute("INSERT INTO lab52.dwd_orders52 VALUES ('顧客甲','EUR',20,'WITHDRAW',1699999999998)");
            s.execute("CREATE TABLE lab52.dim_fx_rate(currency varchar,usd_rate decimal(38,8),points decimal(38,8),label varchar)");
            s.execute("INSERT INTO lab52.dim_fx_rate VALUES ('EUR',1.20,4.00,'合成歐元')");
            try (var rs = s.executeQuery(query)) {
                check(rs.next() && "EUR".equals(rs.getString("currency")) && "顧客甲".equals(rs.getString("user_id")),"group");
                var base = rs.getBigDecimal("base_val");
                List<String> fields = new ArrayList<>();
                for (int i=1; i<=rs.getMetaData().getColumnCount(); i++) fields.add(rs.getString(i));
                check(!rs.next(),"one result");
                var mapper = new ObjectMapper();
                String value = python(script + "\nrow=" + mapper.writeValueAsString(fields)
                    + "\nexpected_sql=" + mapper.writeValueAsString(query) + "\n" + """
                    class ResultCursor:
                        def execute(self, sql):
                            assert sql == expected_sql
                        def fetchall(self):
                            return [row]
                    result = execute_and_write_target(ResultCursor(), int(row[-1]))
                    assert result['status']=='READY' and len(result['baseline_rows'])==1
                    entry = result['baseline_rows'][0]
                    assert entry['dimensions']['currency']=='EUR' and entry['composite_key']==row[1]
                    print(entry['base_val'])
                    """);
                check(base.compareTo(new BigDecimal(value))==0,"baseline row");
                System.out.println("preview=DRY_RUN_COMPLETED rows_written=0 formatted_base=" + value);
                return base;
            }
        }
    }

    static void run(Table t) throws Exception {
        var cases = List.of(List.of(QUAL), List.of(QUAL,"points"), List.of("points",QUAL), List.of("label",QUAL));
        var cells = Map.of(QUAL,"1.20","points","4.00","label","合成歐元");
        byte[] key = Bytes.toBytes("EUR");
        var row = event("EUR","12.50","WITHDRAW");
        int n = 0;
        for (var columns : cases) {
            n++;
            if (n != 3) {
                String added = n==1 ? QUAL : n==2 ? "points" : "label";
                t.put(new Put(key).addColumn(CF,Bytes.toBytes(added),Bytes.toBytes(cells.get(added))));
            }
            var direct = t.get(new Get(key));
            for (String col : columns)
                check(cells.get(col).equals(Bytes.toString(direct.getValue(CF,Bytes.toBytes(col)))),"direct "+col);
            var bundle = generate(n,columns);
            var query = sql(bundle.pythonScript());
            String q = bundle.summary().getFxQualifier();
            check(query.contains("CAST(fx." + q + " AS DECIMAL(38, 8))"),"SQL field");
            var base = q.equals("label") ? null : baseline(query,bundle.pythonScript());
            try (var registry = new DimensionLookupRegistry();
                 var script = new GroovySandboxEngine().compile(bundle.summary().getFeatureCode(),1,bundle.groovyScript())) {
                var provider = new HBaseLookupProvider();
                registry.registerProvider(provider);
                provider.registerOrUpdateSpec(spec(n));
                check(script.filter(row),"withdraw");
                var enriched = script.lookup(row,registry);
                var rate = (BigDecimal)enriched.get("fx_rate_usd");
                var delta = script.extractMetric(row,enriched);
                var state = BuiltInAccumulators.applyAdd(null,delta,TS);
                var fixed = script.postCompute(TimeBucketWindowView.build("LIFETIME","SUM",0L,
                    new BigDecimal("100"),Map.of(0L,state),TS));
                var combined = base==null ? null : script.postCompute(TimeBucketWindowView.build("LIFETIME","SUM",0L,
                    base,Map.of(0L,state),TS));
                var stats = provider.getStats(CODE).orElseThrow();
                check(stats.remoteFetches()==1 && stats.timeoutFallbacks()==0,"real lookup");
                for (String col : columns)
                    check(cells.get(col).equals(registry.lookupHBaseString(CODE,"EUR",col,"")),"provider "+col);
                System.out.println("EUR cf:usd_rate=1.20 rate=" + rate + " delta=" + delta + " fixed100=" + fixed
                    + " SQL=fx." + q + " H2base=" + base + " combined=" + combined
                    + " remote=" + stats.remoteFetches() + " timeouts=" + stats.timeoutFallbacks());
                var expected = new BigDecimal(FIXED || n<=2 ? "1.20" : n==3 ? "4" : "0");
                check(rate.compareTo(expected)==0 && delta.compareTo(expected.multiply(new BigDecimal("12.50")))==0
                    && fixed.compareTo(delta.add(new BigDecimal("100")))==0,"R52 online observation");
                if (n==1) {
                    var missing = event("NO_RATE","12.50","WITHDRAW");
                    var fallback = script.lookup(missing,registry);
                    check(script.extractMetric(missing,fallback).signum()==0
                        && provider.getStats(CODE).orElseThrow().timeoutFallbacks()==0,"missing row");
                    System.out.println("NO_RATE delta=0 timeouts=0");
                }
                if (base!=null) check(base.compareTo(expected.multiply(new BigDecimal("20")))==0
                    && combined.compareTo(base.add(delta))==0,"R52 baseline observation");
            }
        }
        System.out.println(FIXED ? "explicit and single-column R52 FX PASS" : "R52 observations reproduced (cases 3 and 4 differ from intended USD)");
    }

    public static void main(String[] args) throws Exception {
        isolated(Lookup52::run);
    }

    @FunctionalInterface
    interface Exercise {
        void run(Table t) throws Exception;
    }

    static void isolated(Exercise exercise) throws Exception {
        check(ProcessHandle.current().parent().orElseThrow().pid()==1
            && Files.isDirectory(Path.of("server/zk")) && Files.isDirectory(Path.of("server/data"))
            && NetworkInterface.networkInterfaces().allMatch(n->n.getName().equals("lo")), "requires run.sh");
        try (var pool = new HBaseConnectionPool()) {
            var con = pool.getOrCreate("127.0.0.1",35281,"/lab52",6000);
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
                    exercise.run(t);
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
