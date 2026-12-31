    static com.bdp.common.spi.storage.FeatureOutputRecord value(int version, int amount) {
        var row=new com.bdp.common.spi.storage.FeatureOutputRecord();
        row.setFeatureCode("probeE"); row.setCompositeKey("user7");
        row.setFeatureVersion(version); row.setFinalVal(java.math.BigDecimal.valueOf(amount));
        row.setUpdateTimeMs(TS+version);
        return row;
    }
    static void acceptance(Connection fixture,HBaseSqlExecutor sql,HBaseExplorerService service,HBaseConfigurationFactory factory) throws Exception {
        try(var table=fixture.getTable(NAME)){
            List<String> nativeKeys=new ArrayList<>();
            try(var scan=table.getScanner(new Scan().withStartRow(b("p:01")).withStopRow(b("p:04"),true))){
                for(Result r:scan) if(Bytes.equals(b("ready"),r.getValue(b("stat"),b("state"))))
                    nativeKeys.add(Bytes.toString(r.getRow())+"="+Bytes.toString(r.getValue(b("info"),b("city"))));
            }
            String query="SELECT rowkey, info.city FROM lab44.orders WHERE rowkey LIKE 'p:%' AND rowkey BETWEEN 'p:01' AND 'p:04' AND stat.state='ready'";
            for(int limit:List.of(1,2,3)){
                var q=sql.execute(ENV,ID,new HBaseSqlExecutor.SqlQueryRequest(query+" LIMIT "+limit,null));
                var values=q.rows().stream().map(r->r.get("rowkey")+"="+r.get("info:city")).toList();
                System.out.println("E60 native ready="+nativeKeys+" SQL="+values+" limit="+limit+" truncated="+q.truncated()+" columns="+q.columns());
                check(nativeKeys.size()==2 && values.equals(nativeKeys.subList(0,Math.min(limit,2))) && q.truncated()==(limit==1)
                      && q.columns().equals(List.of("rowkey","info:city")),"native range/predicate/limit");
            }
            expected("UNSUPPORTED_SQL",400,()->sql.execute(ENV,ID,new HBaseSqlExecutor.SqlQueryRequest(
                "SELECT rowkey FROM lab44.orders ORDER BY rowkey",null)));
            table.put(new Put(b("q:empty")).addColumn(b("info"),b("blank"),new byte[0]));
            var empty=service.browseRows(ENV,ID,TABLE,null,"q:",2).rows().get(0).cells();
            check(empty.get("info:blank").value().isEmpty() && empty.get("info:blank").originalBytes()==0 && !empty.containsKey("info:missing"),"empty cell");
            System.out.println("E59 blank cell distinct from missing "+empty);
            var cfg=new HashMap<String,Object>(CONFIG);
            cfg.put("tableName",TABLE);cfg.put("columnFamily","info");cfg.put("clusterCode","e-local");cfg.put("lookupTimeoutMs",8000);
            var lookup=new com.bdp.flink.lookup.HBaseLookupProvider();
            try{
                lookup.registerOrUpdate(42L,"lookup1",1,cfg);
                check("臺北".equals(lookup.lookup("lookup1","p:01").orElseThrow().get("city")),"old family");
                cfg.put("columnFamily","stat");
                lookup.registerOrUpdate(42L,"lookup2",2,cfg);
                var next=lookup.lookup("lookup2","p:01").orElseThrow();
                check(!lookup.supportsTable("lookup1") && next.get("state").equals("ready") && !next.containsKey("city"),"no stale row");
                System.out.println("E77 hot lookup info.city -> stat.state, previous alias retired, new="+next);
            }finally{lookup.close();}
            cfg.put("columnFamily","info");
            var dataSource=new com.bdp.datasource.service.DatasourceService(null,null,null,null,null,null,null,null,null,null,null) {
                @Override public com.bdp.common.dto.flink.ResolvedStorageSpecDto requireActiveVerifiedDatasource(Long env, Long id){
                    check(env==44L && id==42L,"scoped sink");
                    return new com.bdp.common.dto.flink.ResolvedStorageSpecDto(id,"localSink","HBASE_SINK",ID,"HBASE",1,TABLE,cfg,Map.of());
                }
            };
            var live=new com.bdp.feature.service.LiveFeatureStorageAccessor(dataSource,factory,null,new ObjectMapper());
            for(int revision:List.of(1,2)){
                var baseline=new com.bdp.feature.service.FeatureStorageAccessor.BaselineWriteRow("probeE","user7",Map.of(),
                    java.math.BigDecimal.valueOf(revision==1?15:90),TS,revision);
                check(live.writeHBaseBaselines(ENV,42L,"probeE",revision,List.of(baseline),()->{})==1,"baseline write");
            }
            expected("STALE_BASELINE_WRITER_FENCED",409,()->live.writeHBaseBaselines(ENV,42L,"probeE",1,List.of(),()->{}));
            var initial=live.readOnlineValue(ENV,42L,"probeE","user7").orElseThrow();
            check(initial.version()==2 && initial.totalVal().intValueExact()==90,"V2 fenced baseline");
            System.out.println("E77 product CAS baseline v1 -> v2 -> v1 rejected 409 "+initial);
            var old=new com.bdp.flink.sink.HBaseFeatureSink();
            var fresh=new com.bdp.flink.sink.HBaseFeatureSink();
            byte[] key=b("probeE|user7"),cf=b("info"),v=b("feature_version");
            try{
                old.open(cfg); fresh.open(cfg);
                old.writeFeature(value(1,15));
                fresh.writeFeature(value(2,90));fresh.flush();
                var newer=table.get(new Get(key));
                check(Bytes.equals(b("2"),newer.getValue(cf,v)),"new version");
                boolean obsolete=table.checkAndMutate(key,cf).qualifier(v).ifEquals(b("1")).thenPut(new Put(key).addColumn(cf,v,b("1")));
                check(!obsolete,"native CAS refuses old expected version");
                System.out.println("E77 native stale CAS accepted="+obsolete+" initial stored version=2 total=90");
                Thread.sleep(20);
                old.flush();
                var actual=table.get(new Get(key));
                String version=Bytes.toString(actual.getValue(cf,v));
                String total=Bytes.toString(actual.getValue(cf,b("total_val")));
                System.out.println("E77 delayed old HBaseFeatureSink.flush version="+version+" total="+total);
                System.out.println("E77 online after stale flush "+live.readOnlineValue(ENV,42L,"probeE","user7"));
                if(!"2".equals(version)||!"90".equals(total))System.out.println("FAIL E77 delayed old sink overwrote new version");
                else System.out.println("PASS E77 stale write blocked");
                check("2".equals(version) && "90".equals(total), "E77 regression");
                var readback = live.readOnlineValue(ENV,42L,"probeE","user7").orElseThrow();
                check(readback.version()==2 && readback.totalVal().intValueExact()==90,"readable after delayed write");
                old.writeFeature(value(2,83));
                old.flush();
                check(live.readOnlineValue(ENV,42L,"probeE","user7").orElseThrow().totalVal().intValueExact()==83,"same version update");
                old.writeFeature(value(2,77));
                fresh.writeFeature(value(3,35));
                fresh.flush();
                old.flush();
                var third=live.readOnlineValue(ENV,42L,"probeE","user7").orElseThrow();
                check(third.version()==3 && third.totalVal().intValueExact()==35,"newer than fence");
                System.out.println("PASS R156 same v2=83 then v3=35 rejects delayed v2=77");
            }finally{old.close();fresh.close();}
        }
    }
