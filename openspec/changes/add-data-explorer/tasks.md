## 1. Backend Module & Cluster Layer

- [x] 1.1 Create `platform-data-explorer` Maven module with `hbase-shaded-client:2.6.2` (exclusions), `kafka-clients`, and `jsqlparser:4.9`, and wire into root `pom.xml`, `platform-server/pom.xml`, and `SpaWebConfig`.
- [x] 1.2 Implement `ExplorerClusterRegistry` and `ExplorerClientCache` with endpoint deduplication, strict timeouts, and eviction on connection failures.

## 2. Kafka & HBase APIs

- [x] 2.1 Implement `KafkaMessageDecoder`, `KafkaExplorerDtos`, `KafkaExplorerService`, `ExplorerClustersController`, and `KafkaExplorerController`.
- [x] 2.2 Implement `HBaseCellCodec`, `HBaseExplorerDtos`, `HBaseExplorerService`, and `HBaseExplorerController`.
- [x] 2.3 Implement `HBaseQueryPlan`, `HBaseSqlTranslator`, `HBaseSqlExecutor`, and `HBaseSqlController`.
- [x] 2.4 Add and pass unit tests (`HBaseSqlTranslatorTest` 14 tests, `KafkaMessageDecoderTest` 5 tests).

## 3. Frontend UI & Integration

- [x] 3.1 Add TypeScript DTOs in `platform-ui/src/types/api.ts` and API methods in `platform-ui/src/api/client.ts`.
- [x] 3.2 Add `nav.explorer` and `exp.*` keys to all 4 locales (`zhTW`, `zhCN`, `ja`, `en`).
- [x] 3.3 Build `ValueViewer`, `ResultGrid`, `DataExplorerPage`, `KafkaExplorer`, `HBaseExplorer`, and `HBaseSqlConsole`.
- [x] 3.4 Integrate `/explorer` route in `App.tsx` (including 5-item mobile bottom nav), `CommandPalette.tsx`, and `ClusterOpsPage.tsx` topology nodes.

## 4. Build & Live Verification

- [x] 4.1 Run `npm run build`, copy `dist/*` to `platform-server/src/main/resources/static/`, package `platform-server`, and restart server on port 18080.
- [x] 4.2 Run live API smoke tests (clusters, Kafka overview/topics/messages/produce/keyword, HBase namespaces/tables/rows, SQL GET/COUNT/projection-widening/prefix-LIKE/DELETE-rejection).
- [x] 4.3 Complete live browser QA at 1440×900 (Day/Night) and 390×844 (5-item mobile bottom nav overflow check) and validate screenshot.
- [x] 4.4 Run `openspec validate add-data-explorer --strict`.
