## Context

The live stack runs Kafka 4.4.0 (KRaft, `127.0.0.1:9092`), HBase 3.0.1 Standalone (`127.0.0.1:2181`, no Hadoop), Flink 2.3.1, and Doris 4.2.0. The Spring Boot control plane (`platform-server`) scans `com.bdp.*` and already depends on `hbase-shaded-client:2.6.2` (with SLF4J/reload4j exclusions) and `kafka-clients:3.8.0`.

## Decisions

1. **No Apache Phoenix**: Phoenix 5.x does not support HBase 3.0.1 and requires server-side RegionServer coprocessor jars. Instead, we implement a lightweight pure-Java translator (`HBaseSqlTranslator`) using JSqlParser 4.9 (already present in the local Maven repository) emitting immutable `HBaseQueryPlan` records executed via standard HBase client APIs.
2. **Projection widening for `SingleColumnValueFilter`**: When a `SELECT` lists specific columns and filters on another column, `fetchColumns` is widened to include the filter column so HBase does not skip checking it, then output rows are projected back to `projectedColumns`.
3. **No `FirstKeyOnlyFilter` with column filters in `COUNT(*)`**: `COUNT(*)` with residual filters uses `userFilter` + `KeyOnlyFilter` only, preventing `FirstKeyOnlyFilter` from short-circuiting before the filtered column is inspected.
4. **Stateless Kafka browser**: Each `/messages` call creates a short-lived `KafkaConsumer<byte[], byte[]>` without `group.id` and with `enable.auto.commit=false`, bounded by a 4-second wall clock and 5,000-record keyword scan cap. Message payloads are never logged.
5. **Conservative safety surface**: No topic deletion, topic purge, or offset reset; HBase SQL is strictly read-only.
6. **Frontend modularization**: Data Explorer UI is decomposed into 6 focused files (`DataExplorerPage`, `KafkaExplorer`, `HBaseExplorer`, `HBaseSqlConsole`, `ValueViewer`, `ResultGrid`) reusing `useModalBehavior`, Day/Night Tailwind tokens, and all 4 locale dictionaries.
