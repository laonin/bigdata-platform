import com.bdp.cluster.connectivity.HBaseConfigurationFactory;
import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.explorer.cluster.*;
import com.bdp.explorer.hbase.*;
import com.bdp.explorer.hbase.HBaseExplorerDtos.*;
import com.bdp.explorer.hbase.sql.HBaseSqlExecutor;
import java.net.NetworkInterface;
import java.nio.file.*;
import java.util.*;
import org.apache.hadoop.hbase.*;
import org.apache.hadoop.hbase.client.*;
import org.apache.hadoop.hbase.util.Bytes;

public final class Explorer44 {
    static final String ID = "fixture44", TABLE = "lab44:orders";
    static final long ENV = 44L, TS = 1700000000044L;
    static final TableName NAME = TableName.valueOf(TABLE);
    static final List<String> KEYS = List.of("a:00", "p:01", "p:02", "p:03", "p:04", "z:00", "城:01", "城:02");
    static final Map<String,Object> CONFIG = Map.of("zkQuorum","127.0.0.1","zkPort",34481,
        "znodeParent","/lab44","simpleUsername","lab44reader","rpcTimeoutMs",5000);

    // Only the target lookup is supplied by the fixture. No platform database or active environment.
    static final class Registry extends ExplorerClusterRegistry {
        int calls;
        Registry() { super(null,null,null,null,null,null,"","",34481); }

        @Override public ResolvedHBaseExplorerTarget resolveHBase(Long environmentId, String clusterId) {
            check(Long.valueOf(ENV).equals(environmentId) && ID.equals(clusterId), "fixture coordinates");
            calls++;
            return new ResolvedHBaseExplorerTarget(new HBaseClusterInfo(ID, ID, "127.0.0.1",
                34481, "fixture", 44L, ENV, 1, "ACTIVE", false), CONFIG, Map.of());
        }
    }
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    static byte[] b(String s) { return Bytes.toBytes(s); }

    static void seed(Connection connection, Admin admin) throws Exception {
        admin.createNamespace(NamespaceDescriptor.create("lab44").build());
        var desc = TableDescriptorBuilder.newBuilder(NAME)
            .setColumnFamily(ColumnFamilyDescriptorBuilder.newBuilder(b("info")).setMaxVersions(2).build())
            .setColumnFamily(ColumnFamilyDescriptorBuilder.of("stat")).build();
        admin.createTable(desc, new byte[][]{b("p:03")});
        try (var table = connection.getTable(NAME)) {
            List<Put> puts = new ArrayList<>();
            for (int i = 0; i < KEYS.size(); i++) {
                var p = new Put(b(KEYS.get(i)));
                p.addColumn(b("info"),b("city"),TS,b(i % 2 == 1 ? "臺北" : "高雄"));
                p.addColumn(b("stat"),b("state"),TS,b(i % 2 == 1 ? "ready" : "open"));
                if (i == 1) {
                    p.addColumn(b("info"),b("city"),TS-1,b("舊值"));
                    p.addColumn(b("info"),b("備註"),TS,b("測試商品甲"));
                    p.addColumn(b("stat"),b("raw"),TS,new byte[]{0,1,2});
                }
                puts.add(p);
            }
            table.put(puts);
            var history = table.get(new Get(b("p:01")).addColumn(b("info"),b("city")).readVersions(2));
            check(history.size()==2, "two versions stored");
            System.out.println("seed rows=" + puts.size() + " versions=" + history.size());
        }
    }

    static List<String> keys(RowPageResponse page) {
        return page.rows().stream().map(RowItem::rowkey).toList();
    }
    static void pages(HBaseExplorerService service, String prefix, int size, List<String> expected) {
        String next = null;
        var all = new ArrayList<String>();
        do {
            var page = service.browseRows(ENV, ID, TABLE, next, prefix, size);
            System.out.printf("page prefix=%s start=%s limit=%d keys=%s more=%s next=%s%n",
                prefix,next,size,keys(page),page.hasMore(),page.nextStartRow());
            int end = Math.min(all.size()+size,expected.size());
            check(expected.subList(all.size(),end).equals(keys(page)), "page contents");
            all.addAll(keys(page));
            next = page.nextStartRow();
            check(page.hasMore() == (end < expected.size()), "hasMore");
            check(Objects.equals(next,page.hasMore() ? expected.get(end) : null), "next cursor");
        } while (next != null);
        check(all.equals(expected), "combined pages");
    }

    static void expected(String code, int status, Runnable op) {
        try { op.run(); } catch (BdpException e) {
            System.out.println("expected error " + e.getErrorCode() + " " + e.getHttpStatus());
            check(code.equals(e.getErrorCode()) && e.getHttpStatus()==status, code);
            return;
        }
        throw new AssertionError("missing " + code);
    }

    static void browse(HBaseExplorerService service) {
        var ns = service.listNamespaces(ENV, ID);
        System.out.println("namespaces " + ns);
        check(ns.contains(new NamespaceInfo("lab44",false)), "namespace");
        var tables = service.listTables(ENV, ID, "lab44");
        System.out.println("tables " + tables);
        check(tables.equals(List.of(new TableSummary(TABLE,"lab44","orders",
            List.of("info","stat"),true,2,false))), "table summary");
        var d = service.getTableDetail(ENV, ID, TABLE);
        System.out.println("families " + d.columnFamilies() + " regions=" + d.regions().size());
        check(d.enabled() && d.columnFamilies().get(0).maxVersions()==2 && d.regions().size()==2
            && d.regions().stream().anyMatch(r -> r.startKey().equals("p:03")), "region split");
        pages(service,null,3,KEYS);
        pages(service,"p:",2,KEYS.subList(1,5));
        pages(service,"城:",1,KEYS.subList(6,8));
        pages(service,"missing:",2,List.of());
        var page = service.browseRows(ENV,ID,TABLE,"p:01","p:",1);
        var row = page.rows().get(0);
        System.out.println("first " + row);
        var city = row.cells().get("info:city");
        check(city.equals(new CellValue("臺北",TS,false,false,6)), "latest UTF8");
        check(row.cells().get("info:備註").value().equals("測試商品甲") && row.cells().get("stat:raw").binary(),
            "qualifier and binary");
        check(page.columns().equals(List.of("info:city","info:備註","stat:raw","stat:state")), "column names");
        expected("TABLE_NOT_FOUND",404,()->service.browseRows(ENV,ID,"lab44:missing",null,null,2));
        expected("TABLE_NOT_FOUND",404,()->service.getTableDetail(ENV,ID,"lab44:missing"));
        expected("INVALID_ARGUMENT",400,()->service.getTableDetail(ENV,ID," "));
        System.out.println("BROWSE baseline PASS");
    }

    static void query(HBaseSqlExecutor sql, String operation, String statement, List<String> expected) {
        var result = sql.execute(ENV, ID, new HBaseSqlExecutor.SqlQueryRequest(statement,null));
        System.out.printf("sql %s columns=%s rows=%s%n",result.plan().get("operation"),result.columns(),result.rows());
        check(operation.equals(result.plan().get("operation")), "plan " + operation);
        var actual = result.rows().stream().map(r->r.get(operation.equals("COUNT_SCAN")?"total":"rowkey")).toList();
        check(expected.equals(actual) && !result.truncated(), "sql result " + operation);
        if (!operation.equals("COUNT_SCAN")) {
            check(result.columns().equals(List.of("rowkey","info:city")), "projection");
            for (var r : result.rows()) {
                int index = KEYS.indexOf(r.get("rowkey"));
                check((index % 2 == 1 ? "臺北" : "高雄").equals(r.get("info:city")), "SQL city");
            }
        }
    }

    static void queries(HBaseSqlExecutor sql) {
        String select = "SELECT rowkey, info.city FROM lab44.orders WHERE ";
        query(sql,"GET",select+"rowkey = '城:01'", List.of("城:01"));
        query(sql,"GET",select+"rowkey = 'none'", List.of());
        query(sql,"MULTI_GET",select+"rowkey IN ('p:02','p:04')", List.of("p:02","p:04"));
        query(sql,"PREFIX_SCAN",select+"rowkey LIKE 'p:%' AND stat.state = 'ready'", List.of("p:01","p:03"));
        query(sql,"RANGE_SCAN",select+"rowkey > 'p:01' AND rowkey <= 'p:03'", List.of("p:02","p:03"));
        query(sql,"COUNT_SCAN","SELECT COUNT(*) AS total FROM lab44.orders WHERE info.city = '臺北'",List.of("4"));
        expected("TABLE_NOT_FOUND",404,()->sql.execute(ENV,ID,
            new HBaseSqlExecutor.SqlQueryRequest("SELECT * FROM lab44.missing",null)));
        query(sql,"COUNT_SCAN","SELECT COUNT(*) AS total FROM lab44.orders WHERE rowkey LIKE 'p:%'",List.of("4"));
        query(sql,"MULTI_GET",select+"rowkey IN ('p:02','z:00')", List.of("p:02","z:00"));
        System.out.println("SQL baseline PASS");
    }

    static void compare(String label, Object expected, Object actual) {
        System.out.println((expected.equals(actual) ? "MATCH " : "DIFF ") + label
            + " expected=" + expected + " actual=" + actual);
    }

    // Exercise Spring request binding and JSON serialization without a web server or a live repository.
    static JsonNode mvcPage(MockMvc mvc, String prefix, String start, String cursor) throws Exception {
        var request = get("/api/v1/explorer/hbase/{clusterId}/tables/{table}/rows", ID, "lab44:packed")
            .header("X-BDP-Environment","lab44").param("prefix",prefix).param("limit","1");
        if (start!=null) request.param("startRow",start);
        if (cursor!=null) request.param("cursor",cursor);
        var response = mvc.perform(request).andReturn().getResponse();
        check(response.getStatus()==200, "MockMvc GET");
        var result = new ObjectMapper().readTree(response.getContentAsByteArray());
        check("OK".equals(result.path("code").asText()), "API success");
        return result.get("data");
    }

    static void controller(HBaseExplorerService service, String literal) throws Exception {
        var resolver = new EnvironmentContextResolver(null) {
            @Override public EnvironmentContext resolveForRead(String header, String query) {
                check("lab44".equals(header) && query==null, "environment");
                return new EnvironmentContext(ENV,"lab44",false);
            }
        };
        var mvc = MockMvcBuilders.standaloneSetup(new HBaseExplorerController(service,resolver)).build();
        var first = mvcPage(mvc,"sku:",null,null);
        check(first.path("hasMore").asBoolean() && first.path("nextStartRow").isNull()
            && first.path("nextCursor").isTextual(), "API binary cursor");
        var second = mvcPage(mvc,"sku:",null,first.path("nextCursor").textValue());
        var raw = second.at("/rows/0");
        var text = mvcPage(mvc,"sku:",literal,null).at("/rows/0");
        check(raw.path("rowkeyBinary").asBoolean() && !text.path("rowkeyBinary").asBoolean()
            && raw.path("rowkey").asText().equals(literal) && text.path("rowkey").asText().equals(literal)
            && raw.at("/cells/info:id/value").asText().equals("2")
            && text.at("/cells/info:id/value").asText().equals("literal"), "API display collision");
        System.out.println("MockMvc GET rows -> raw cursor id=2, literal startRow id=literal PASS");
    }

    static void boundaries(HBaseExplorerService service, HBaseSqlExecutor sql,
                           Connection fixture, Admin admin) throws Exception {
        var onlyP = KEYS.subList(1,5);
        compare("browse prefix=p: start=a:00", onlyP,
            keys(service.browseRows(ENV, ID, TABLE, "a:00", "p:", 10)));
        compare("browse prefix=p: start=p:02", onlyP.subList(1,4),
            keys(service.browseRows(ENV, ID, TABLE, "p:02", "p:", 10)));
        for (String bounds : List.of("rowkey >= 'a:00'", "rowkey <= 'z:00'",
                "rowkey BETWEEN 'p:01' AND 'p:04'")) {
            String statement = "SELECT rowkey, info.city FROM lab44.orders WHERE rowkey LIKE 'p:%' AND " + bounds;
            var result = sql.execute(ENV, ID, new HBaseSqlExecutor.SqlQueryRequest(statement,null));
            compare("SQL " + bounds, onlyP, result.rows().stream().map(r -> r.get("rowkey")).toList());
        }

        String both = " FROM lab44.orders WHERE rowkey LIKE 'p:%' AND rowkey BETWEEN 'a:00' AND 'z:00'";
        var counted = sql.execute(ENV,ID,new HBaseSqlExecutor.SqlQueryRequest("SELECT COUNT(*) AS total"+both,null));
        compare("SQL count prefix+wide range", "4", counted.rows().get(0).get("total"));
        var picked = sql.execute(ENV,ID,new HBaseSqlExecutor.SqlQueryRequest(
            "SELECT rowkey, info.city FROM lab44.orders WHERE rowkey IN ('p:02','z:00') AND rowkey LIKE 'p:%'",null));
        compare("SQL IN+prefix " + picked.plan().get("operation"), List.of("p:02"),
            picked.rows().stream().map(r->r.get("rowkey")).toList());

        // A common packed key: ASCII prefix followed by a four-byte, big-endian number.
        TableName packed = TableName.valueOf("lab44:packed");
        admin.createTable(TableDescriptorBuilder.newBuilder(packed)
            .setColumnFamily(ColumnFamilyDescriptorBuilder.of("info")).build());
        try {
            try (var table = fixture.getTable(packed)) {
                for (int id=1; id<=3; id++) {
                    byte[] key = Bytes.add(b("sku:"), Bytes.toBytes(id));
                    table.put(new Put(key).addColumn(b("info"), b("id"), b(String.valueOf(id))));
                }
            }
            var baseline = service.browseRows(ENV,ID,"lab44:packed",null,"sku:",10);
            check(baseline.rows().size()==3 && baseline.rows().stream().allMatch(RowItem::rowkeyBinary),
                "binary baseline");
            var first = service.browseRows(ENV,ID,"lab44:packed",null,"sku:",1);
            check(first.hasMore() && first.nextCursor()!=null && first.nextStartRow()==null && keys(first).equals(keys(baseline).subList(0,1)),
                "binary cursor");
            var second = service.browseRows(ENV,ID,"lab44:packed",null,"sku:",2,first.nextCursor());
            System.out.println("packed baseline=" + keys(baseline) + " first=" + keys(first)
                + " cursor=" + first.nextCursor() + " resumed=" + keys(second) + " more=" + second.hasMore());
            compare("packed page 2", keys(baseline).subList(1,3), keys(second));
            check(!second.hasMore() && second.nextCursor()==null && second.nextStartRow()==null, "end of packed");
            // Add a literal key whose display is identical to the second binary key.
            String literal = "sku:\\x00\\x00\\x00\\x02";
            try (var table = fixture.getTable(packed)) {
                table.put(new Put(b(literal)).addColumn(b("info"),b("id"),b("literal")));
            }
            String cursor = null;
            var seen = new ArrayList<String>();
            Set<String> cursors = new HashSet<>();
            do {
                var part = service.browseRows(ENV,ID,"lab44:packed",null,"sku:",1,cursor);
                check(part.rows().size()==1, "one packed row");
                var item = part.rows().get(0);
                String id = item.cells().get("info:id").value();
                seen.add(id);
                check(item.rowkeyBinary()!=id.equals("literal"), "binary flag");
                if (id.equals("2") || id.equals("literal")) check(literal.equals(item.rowkey()), "collision");
                cursor = part.nextCursor();
                check(part.hasMore()==(cursor!=null) && (cursor==null || cursors.add(cursor)), "cursor progress");
                check(Objects.equals(part.nextStartRow(), id.equals("3") ? literal : null), "legacy text only");
            } while (cursor!=null);
            check(seen.equals(List.of("1","2","3","literal")), "no collision");
            var manual = service.browseRows(ENV,ID,"lab44:packed",literal,"sku:",1);
            check(manual.rows().get(0).cells().get("info:id").value().equals("literal"), "literal start");
            var sqlLiteral = sql.execute(ENV,ID,new HBaseSqlExecutor.SqlQueryRequest(
                "SELECT rowkey, info.id FROM lab44.packed WHERE rowkey = '"+literal+"'",null));
            check(sqlLiteral.rowCount()==1 && sqlLiteral.rows().get(0).get("info:id").equals("literal"),"literal get");
            controller(service,literal);
            System.out.println("packed collision ordered ids=" + seen + " manual + SQL literal PASS");
        } finally {
            admin.disableTable(packed);
            admin.deleteTable(packed);
        }
    }

    static void regression(HBaseExplorerService service, HBaseSqlExecutor sql) throws Exception {
        var empty = service.browseRows(ENV,ID,TABLE,"z:00","p:",1);
        check(empty.rows().isEmpty() && !empty.hasMore() && empty.nextCursor()==null, "outside prefix");
        var first = service.browseRows(ENV,ID,TABLE,null,"城:",1);
        var wire = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(first);
        check(wire.path("nextStartRow").asText().equals("城:02") && wire.path("nextCursor").isTextual(), "JSON");
        var last = service.browseRows(ENV,ID,TABLE,null,"城:",1,wire.get("nextCursor").asText());
        check(keys(last).equals(List.of("城:02")) && !last.hasMore(), "Chinese resume");
        expected("INVALID_ARGUMENT",400,()->service.browseRows(ENV,ID,TABLE,"城:01","城:",1,first.nextCursor()));
        expected("INVALID_ARGUMENT",400,()->service.browseRows(ENV,ID,TABLE,null,"城:",1,"v1."));
        System.out.println("Chinese cursor + JSON, empty prefix intersection PASS");
        String select = "SELECT rowkey, info.city FROM lab44.orders WHERE ";
        query(sql,"GET",select+"rowkey LIKE 'p:%' AND rowkey IN ('z:00','p:02')",List.of("p:02"));
        query(sql,"RANGE_SCAN",select+"'p:01' < rowkey AND 'p:03' >= rowkey AND rowkey LIKE 'p:%'",
            List.of("p:02","p:03"));
        query(sql,"PREFIX_SCAN",select+"rowkey LIKE '城%' AND rowkey LIKE '城:0%'",List.of("城:01","城:02"));
        query(sql,"RANGE_SCAN",select+"rowkey >= 'p:03' AND rowkey <= 'p:03'",List.of("p:03"));
        for (String where : List.of("rowkey = 'a:00' AND rowkey = 'z:00'",
                "rowkey IN ('a:00','p:01') AND rowkey IN ('z:00')",
                "rowkey LIKE 'p:%' AND rowkey >= 'z:00'",
                "rowkey <= 'p:02' AND rowkey > 'p:02'",
                "rowkey = 'p:01' AND 'p:01' < rowkey",
                "rowkey LIKE 'p:%' AND rowkey LIKE '城:%'",
                "rowkey LIKE '城:%' AND rowkey IN ('a:00','p:01')",
                "rowkey BETWEEN 'z:00' AND 'a:00'")) {
            var rows = sql.execute(ENV,ID,new HBaseSqlExecutor.SqlQueryRequest(select+where,null));
            var count = sql.execute(ENV,ID,new HBaseSqlExecutor.SqlQueryRequest(
                "SELECT COUNT(*) AS total FROM lab44.orders WHERE "+where,null));
            check(rows.rows().isEmpty() && !rows.truncated() && Boolean.TRUE.equals(rows.plan().get("emptyResult"))
                && count.rows().equals(List.of(Map.of("total","0"))) && !count.truncated(),where);
            System.out.println("empty SELECT + COUNT=0 " + where);
        }
        expected("TABLE_NOT_FOUND",404,()->sql.execute(ENV,ID,new HBaseSqlExecutor.SqlQueryRequest(
            "SELECT COUNT(*) FROM lab44.missing WHERE rowkey='a' AND rowkey='b'",null)));
        System.out.println("R47 regression PASS");
    }

    public static void main(String[] args) throws Exception {
        check(ProcessHandle.current().parent().orElseThrow().pid()==1
            && Files.isDirectory(Path.of("server/zk")) && Files.isDirectory(Path.of("server/data"))
            && NetworkInterface.networkInterfaces().allMatch(n->n.getName().equals("lo")), "requires run.sh");
        var reg = new Registry();
        try (var material = new KeytabMaterializer(Path.of("tmp/lab44").toAbsolutePath());
             var factory = new HBaseConfigurationFactory(material);
             var fixture = ConnectionFactory.createConnection(factory.buildHadoopConfiguration(CONFIG));
             var admin = fixture.getAdmin()) {
            var meta = admin.getClusterMetrics();
            System.out.println("client=" + org.apache.hadoop.hbase.util.VersionInfo.getVersion()
                + " server=" + meta.getHBaseVersion() + " master=" + meta.getMasterName()
                + " live=" + meta.getLiveServerMetrics().keySet());
            check(meta.getLiveServerMetrics().size()==1 && admin.listTableNames().length==0,"fresh standalone");
            var cache = new ExplorerClientCache(material,factory);
            try {
                seed(fixture,admin);
                var service = new HBaseExplorerService(reg,cache);
                browse(service);
                var sql = new HBaseSqlExecutor(reg,cache,service);
                queries(sql);
                boundaries(service,sql,fixture,admin);
                regression(service,sql);
                System.out.println("fixture target lookups=" + reg.calls + " leases=" + factory.getInFlightCount(ID,1));
                check(factory.isContextAlive(ID,1) && factory.getInFlightCount(ID,1)==0,"leases");
            } finally {
                cache.closeAll();
                factory.evictCluster(ID);
                if (admin.tableExists(NAME)) {
                    if (admin.isTableEnabled(NAME)) admin.disableTable(NAME);
                    admin.deleteTable(NAME);
                }
                admin.deleteNamespace("lab44");
                check(admin.listTableNames().length==0 && !factory.isContextAlive(ID,1)
                    && Arrays.stream(admin.listNamespaceDescriptors()).noneMatch(n->n.getName().equals("lab44")),
                    "cleanup");
                System.out.println("fixture table & namespace removed; reader closed");
                admin.shutdown();
            }
        }
    }
}
