# dynamic-feature-runtime Specification

## Purpose

使常駐 Flink Job 透過定時掃描 MySQL 免重啟熱加載新註冊的 HBase 關聯表與 Groovy 特徵腳本，支援多格式解析、帶緩存 HBase 熱查拼接、自由維度組合扇出、豐富統計函數與離線拼接實時計算，寫入 HBase 或 Doris 並回調標記已上線。

## Requirements

### Requirement: Zero-restart hot-loading of both HBase lookup tables and Groovy features
The Flink Job SHALL periodically poll MySQL (every 5 to 10 seconds by default) to dynamically hot-load newly registered or updated `HBASE_LOOKUP` data sources and ready `status = 0` Groovy features without restarting the job.

#### Scenario: Hot-load newly configured HBase table and dependent Groovy feature
- **WHEN** a user registers a new HBase lookup table on the platform and confirms a new Groovy feature referencing it
- **THEN** the running Flink Job polls and registers the new HBase table metadata with shared cluster connection pooling and local TTL cache first, compiles and activates the Groovy script, and evaluates events without job restart

#### Scenario: Isolate single feature script error
- **WHEN** a hot-loaded Groovy script fails compilation or throws runtime errors beyond the circuit-breaker threshold
- **THEN** the Flink Job isolates and disables only that feature, keeps all other features unaffected, and reports the failure to the platform

### Requirement: Multi-format event parsing and dynamic multi-dimension fan-out
The Flink Job SHALL parse both `canal-json` (including `INSERT`, `UPDATE`, and `DELETE` semantics) and flat JSON with `table_name` routing, and dynamically fan out each matched event by the composite dimension keys configured on each active feature.

#### Scenario: Route single flat-JSON stream across multiple dimension combinations
- **WHEN** an incoming flat-JSON Kafka event with `table_name = "fin_ledger"` matches Feature A (`["user_id"]`) and Feature B (`["user_id", "currency"]`)
- **THEN** the runtime emits separate keyed records partitioned by each feature's composite dimension key so both dimension combinations aggregate independently in parallel

#### Scenario: Handle canal-json update and delete events accurately
- **WHEN** a `canal-json` event arrives with `type = "UPDATE"` containing `old` and `data` payloads
- **THEN** the runtime applies retract/delta semantics accurately so cumulative aggregates are not double counted

### Requirement: Cached HBase hot-lookup, rich statistical accumulators, and lifetime stitching
The Flink Job SHALL provide Groovy scripts with cached HBase lookup APIs (`ctx.lookupHBase`), built-in stateful accumulators (including Sum, Count, Min, Max, Welford variance/standard deviation, distinct count, and time-bucketed YoY/MoM/DoD comparisons), and cutoff `T0` stitching of Doris/HBase offline baselines with real-time Kafka increments.

#### Scenario: Enrich event via cached HBase lookup and compute variance or period comparison
- **WHEN** a Groovy script looks up an exchange rate from a hot-loaded HBase table and updates a Welford stats or time-bucket comparison accumulator
- **THEN** the runtime serves repeated HBase lookups from local TTL cache, updates bounded Flink keyed state in $O(1)$ space per bucket, and writes the resulting metric to HBase or Doris

#### Scenario: Stitch Doris offline baseline and real-time increments at cutoff T0
- **WHEN** a lifetime feature with cutoff `T0` receives Kafka events spanning before and after `T0`
- **THEN** the runtime ignores events with `event_time <= T0`, accumulates only `event_time > T0` onto the `T0` baseline, and outputs the stitched value to HBase or Doris

### Requirement: Idempotent online callback after parallel activation
The Flink Job SHALL callback the feature platform to transition a feature from `status = 0` to online (`status = 1`) once parallel subtasks confirm activation.

#### Scenario: Subtask activation triggers idempotent online callback
- **WHEN** all subtasks activate feature version `V`
- **THEN** the job invokes the platform callback endpoint idempotently by `(feature_id, version)` and updates the MySQL record to `status = 1`
