## Why

Engineers operating the Big Data Platform need a built-in way to inspect live Kafka topics/messages and browse/query HBase tables directly inside the unified web console, without dropping into WSL CLI tools or deploying heavy external services such as Apache Phoenix (which lacks HBase 3.0.1 support and requires server-side jars).

## What Changes

- Add a new backend Maven module `platform-data-explorer` (`com.bdp.explorer`) wired into `platform-server` with REST routes under `/api/v1/explorer`.
- Add a server-side cluster registry (`ExplorerClusterRegistry`) resolving `default` clusters from `application.yml` and `ds-<id>` entries from `ACTIVE` datasources in `bdp_datasource`, deduplicated by endpoint, paired with a lazy client cache (`ExplorerClientCache`).
- Add Kafka UI-style endpoints: cluster overview, topic list/detail/config (sensitive values masked), create topic, stateless bounded message browser (LATEST/EARLIEST/OFFSET/TIMESTAMP, partition & keyword filters, strict UTF-8/JSON/TEXT/BINARY decoding, 64 KB cap), produce message, and consumer group lag inspection. Destructive operations (delete topic, purge, offset reset) are intentionally omitted.
- Add HBase browsing endpoints: namespaces, tables (skipping `hbase:` unless requested), table schema/regions, and paginated row/cell browsing with binary detection and 64 KB truncation.
- Add a read-only HBase SQL engine backed by JSqlParser 4.9 (`HBaseSqlTranslator` + `HBaseSqlExecutor`) supporting `SELECT`, `SELECT COUNT(*)`, `SHOW TABLES [IN ns]`, and `DESCRIBE|DESC table` with projection widening for filter columns and explicit HTTP 400 `UNSUPPORTED_SQL` rejection for all writes, DDL, JOIN, GROUP BY, HAVING, ORDER BY, DISTINCT, subqueries, UNION, IS NULL, and multi-statement SQL.
- Add a new `/explorer` SPA route and `Data Explorer` UI module (`DataExplorerPage`, `KafkaExplorer`, `HBaseExplorer`, `HBaseSqlConsole`, `ValueViewer`, `ResultGrid`) supporting Day/Night theme, desktop + mobile 5-item bottom navigation, and all 4 locales (`zh-TW`, `zh-CN`, `ja`, `en`).
- Update `ClusterOpsPage` Kafka and HBase topology nodes to navigate to `/explorer` and register `/explorer` in `CommandPalette`.

## Impact

- New module: `platform-data-explorer`
- Modified POMs: root `pom.xml`, `platform-server/pom.xml`
- Modified backend config: `SpaWebConfig.java`
- Modified UI files: `App.tsx`, `CommandPalette.tsx`, `ClusterOpsPage.tsx`, `types/api.ts`, `api/client.ts`, 4 locale files (`zhTW.ts`, `zhCN.ts`, `ja.ts`, `en.ts`)
- No database schema migrations or WSL cluster modifications required.
