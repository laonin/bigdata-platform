INSERT INTO bdp_cluster (id,environment_id,cluster_code,cluster_name,cluster_type,connection_config,physical_cluster_id,is_default,status,health_status)
VALUES (41,1,'qa-doris','QA Doris','DORIS','{}','doris-cluster-881',1,'ACTIVE','UNKNOWN'),
(42,1,'qa-kafka','QA Kafka','KAFKA','{}','kafka-qa-fixture',1,'ACTIVE','UNKNOWN'),
(43,1,'qa-flink','QA Flink','FLINK','{}','flink-qa-fixture',1,'ACTIVE','UNKNOWN');
INSERT INTO bdp_datasource(id,environment_id,cluster_id,datasource_code,datasource_name,datasource_type,connection_config,table_name,physical_verified,event_format)
VALUES (85,1,41,'doris_demo_fin_ledger','QA Ledger','DORIS','{"database":"bdp_demo","tableName":"fin_ledger"}','fin_ledger',1,NULL),
(89,1,41,'doris_onchain_dex_trades','QA Trades','DORIS','{"database":"onchain_analytics","tableName":"onchain_dex_trades"}','onchain_dex_trades',1,NULL),
(90,1,41,'doris_unverified','QA Unverified','DORIS','{"database":"isolated"}','qa_unverified',0,NULL),
(5,1,41,'qa_sink','QA Sink','DORIS_SINK','{"database":"qa_result","tableName":"qa_sink"}','qa_sink',1,NULL),
(92,1,42,'qa_kafka','QA Kafka events','KAFKA','{"topic":"qa_events"}','qa_events',1,'FLAT_JSON');
UPDATE bdp_cluster SET connection_config='{"feHost":"127.0.0.1","username":"qa","queryPort":1,"feHttpPort":2,"beHttpPort":3}' WHERE id=41 AND cluster_code='qa-doris';
UPDATE bdp_cluster SET connection_config='{"bootstrapServers":"127.0.0.1:1","securityProtocol":"PLAINTEXT"}' WHERE id=42 AND cluster_code='qa-kafka';
UPDATE bdp_cluster SET connection_config='{"restUrl":"http://127.0.0.1:1","deploymentMode":"SESSION_REST"}',deployment_mode='SESSION_REST' WHERE id=43 AND cluster_code='qa-flink';
update bdp_datasource set status='PENDING_VERIFICATION' where id=90 and physical_verified=0;
update bdp_datasource set candidate_dimensions='["user_id","currency","channel"]',schema_metadata='{"tableName":"qa_events","fields":{"user_id":"STRING","currency":"STRING","channel":"STRING","biz_type":"STRING","amount":"DECIMAL","event_time":"BIGINT"}}' where id=92;
insert into bdp_storage_coordinate_lock(coordinate_key,environment_id,cluster_id,datasource_id) select concat(c.cluster_type,'::',c.physical_cluster_id,'::',if(c.cluster_type='KAFKA','-',json_unquote(json_extract(d.connection_config,'$.database'))),'::',d.table_name),d.environment_id,d.cluster_id,d.id from bdp_datasource d join bdp_cluster c on c.id=d.cluster_id where d.id in (5,85,89,92) and d.status='ACTIVE';
insert into bdp_storage_coordinate_ref(coordinate_key,cluster_id,datasource_id) select coordinate_key,cluster_id,datasource_id from bdp_storage_coordinate_lock where datasource_id in(5,85,89,92);
INSERT INTO bdp_cluster (id,environment_id,cluster_code,cluster_name,cluster_type,connection_config,physical_cluster_id,status,health_status) VALUES
(520,1,'qa-fx-52','QA lookup fixture','HBASE',JSON_OBJECT('zkQuorum','127.0.0.1','zkPort',1,'znodeParent','/qa52'),'qa-fx-52','ACTIVE','UNKNOWN');
INSERT INTO bdp_datasource(id,environment_id,cluster_id,datasource_code,datasource_name,datasource_type,status,table_name,physical_verified,connection_config,schema_metadata,storage_binding_json)
SELECT d.i,1,520,d.code,d.code,'HBASE_LOOKUP','ACTIVE',d.code,1,JSON_OBJECT('tableName',d.code,'columnFamily','cf','rowKeyRule','currency'),JSON_OBJECT('rowKeyRule','currency','qualifiers',CAST(d.fields AS JSON)),JSON_OBJECT('offlineTable',d.code) FROM
(SELECT 521 i,'fx_multi' code,'["points","usd_rate"]' fields UNION ALL SELECT 522,'fx_single','["usd_rate"]' UNION ALL SELECT 523,'fx_other','["usd_rate","points"]') d;
INSERT INTO bdp_storage_coordinate_lock(coordinate_key,environment_id,cluster_id,datasource_id)
SELECT concat('HBASE::qa-fx-52::default::',table_name),environment_id,cluster_id,id FROM bdp_datasource WHERE id IN (521,522,523) AND cluster_id=520 AND environment_id=1 AND datasource_type='HBASE_LOOKUP';
INSERT INTO bdp_storage_coordinate_ref(coordinate_key,cluster_id,datasource_id)
SELECT coordinate_key,cluster_id,datasource_id FROM bdp_storage_coordinate_lock WHERE cluster_id=520 AND datasource_id IN (521,522,523);
update bdp_datasource set storage_binding_json=json_object('offlineDatasourceId',85),version=version+1 where environment_id=1 and id=92 and datasource_code='qa_kafka' and storage_binding_json is null and exists (select 1 from (select id from bdp_datasource where datasource_code='doris_demo_fin_ledger' and id=85 and environment_id=1) q);
