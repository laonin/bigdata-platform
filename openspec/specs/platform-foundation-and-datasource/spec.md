# platform-foundation-and-datasource Specification

## Purpose

建立大數據平臺（Big Data Platform）的公共數據源資產中心、計算作業管理與可擴展組件運維插件底座（`ComponentOpsProvider`），統一納管多格式 Kafka 源、可熱加載 HBase 關聯表與 Doris/HBase 存儲，支撐實時特徵中心及後續組件運維等子系統擴展。

## Requirements

### Requirement: Shared platform multi-format Kafka and candidate dimension registry
The platform SHALL register and validate shared data source assets (`bdp_datasource`) supporting Kafka `canal-json` and flat JSON (routed by a configurable discriminator field such as `table_name`), combinable dimension attribute lists, and Doris offline/target storage configurations.

#### Scenario: Register flat-JSON multi-table Kafka source with combinable dimensions
- **WHEN** a user registers a Kafka asset under `/api/v1/datasources` with format `flat-json`, discriminator `table_name`, candidate dimensions `["user_id", "currency", "channel"]`, and a Doris storage binding
- **THEN** the platform validates connectivity and schema metadata, persists the shared asset in `bdp_datasource`, and returns a unique `datasource_id`

#### Scenario: Reject unreachable or incomplete data source asset
- **WHEN** a user submits a data source asset missing required endpoints or failing connectivity checks
- **THEN** the platform rejects the request with diagnostic details and writes no record to `bdp_datasource`

### Requirement: Hot-loadable HBase lookup data source management
The platform SHALL allow registering and updating `HBASE_LOOKUP` data source assets (with ZooKeeper endpoint, table name, RowKey rule, column family/qualifier schema, and cache TTL settings) in `bdp_datasource` so running Flink Jobs can hot-load them without restart.

#### Scenario: Register new HBase lookup asset during active job execution
- **WHEN** a user adds a new HBase lookup table (such as `dim_fx_rate`) in the platform data source center
- **THEN** the platform verifies HBase table availability, increments the asset version in `bdp_datasource`, and makes it available to both AI feature authoring and Flink periodic hot-loading

### Requirement: Multi-source compute job management and extensible component ops SPI
The platform SHALL manage Flink compute jobs (`bdp_compute_job`) bound to one or more registered `datasource_id` entries under `/api/v1/jobs`, and expose a pluggable component operations interface (`/api/v1/ops`) for inspecting and extending Kafka, Flink, Doris, and HBase operational capabilities.

#### Scenario: Launch Flink job bound to multiple shared data sources
- **WHEN** an operator starts a Flink Job specifying multiple valid Kafka `datasource_id` entries and HBase/Doris sinks
- **THEN** the platform submits the job, records `job_id` and bindings in `bdp_compute_job`, and reports running status

#### Scenario: Query component operational health via extensible ops provider
- **WHEN** a user or module queries `/api/v1/ops/components`
- **THEN** the platform invokes registered `ComponentOpsProvider` plugins to return live health and endpoint status for managed Kafka, HBase, Flink, and Doris instances without coupling ops logic to the feature module
