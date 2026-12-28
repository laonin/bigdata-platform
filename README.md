# Big Data & AI Real-Time Feature Platform (BDP)

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

An extensible, multi-environment real-time streaming feature engineering, cluster operations, and data exploration control plane built on **Apache Flink 2.3**, **Apache Kafka 4.4 (KRaft)**, **Apache HBase 3.0**, **Apache Doris (4.2 & 5.0)**, **Spring Boot 3.3 (Java 17)**, and **React 18 + TypeScript + TailwindCSS**.

---

## Core Capabilities

1. **Multi-Environment & Plugin-Driven Cluster Registry (`platform-cluster`)**
   - Isolated logical environments (`dev` / `staging` / `prod`) with strict cross-environment reference denial and physical storage coordinate (`physicalClusterId`) collision fencing.
   - Dynamic JSON-Schema component plugin SPI (`KAFKA`, `HBASE`, `FLINK`, `DORIS`, and custom registered extensions) with AES-256-GCM encrypted credentials, SASL/Kerberos keytab lease management, and PEM PKCS12 truststore materialization.

2. **AI-Assisted Real-Time Feature Studio & T0 Offline-Online Stitching (`platform-feature-center` + `flink-dynamic-runtime`)**
   - Natural-language / structured intent dialogue compiling deterministic **Groovy** streaming scripts and **Python** offline backfill scripts with AST / pre-flight security sandboxing.
   - **Zero-restart Flink dynamic hot-loading**: single Flink job subscribes to one or more Kafka topics (`flat-json` / `canal-json`), dynamically fans out arbitrary dimension combinations, hot-joins HBase lookup tables without job restarts, and computes `SUM`, `COUNT`, `STDDEV`, `DOD` / `MOM` / `YOY`, and `LIFETIME` (T0 offline Doris backfill + real-time Flink delta stitching).
   - Isolated HTTPS + mTLS Python backfill worker (`offline-backfill-runner`) with cutover watermark alignment and automated online-vs-offline SQL reconciliation.

3. **Multi-Mode Flink Job Operations & Telemetry (`platform-job-ops`)**
   - Supports Flink **Session REST**, **YARN Application**, and **Kubernetes Application** deployment modes with idempotent attempt tracking, workload bearer-token authentication, catch-up lifecycle monitoring (`REPLAYING` -> `WARMING_UP` -> `ONLINE`), and cached zero-write health telemetry.

4. **Unified Multi-Cluster Data Explorer (`platform-data-explorer` + `platform-ui`)**
   - **Kafka UI**: Broker/controller topology, topic creation, partition offsets, consumer group lag, live tailing, and message production.
   - **HBase Browser & Read-Only SQL**: Namespace/table/region inspection, prefix/startRow scanning, and read-only SQL queries.
   - **Doris Multi-Cluster Read-Only SQL Console (Doris 4.2 & 5.0)**: Database/table/column schema browser, lexer-enforced read-only SQL firewall, multi-SQL worksheet with **Run Selected SQL / Run Statement at Cursor**, and context-aware **SQL IntelliSense / Autocomplete** (databases, tables, columns, aliases, and Doris functions).

5. **Enterprise Security & Internationalization (`platform-server` + `platform-ui`)**
   - Spring Security 6.3 Session + CSRF (`X-XSRF-TOKEN`) + RBAC (`ADMIN`, `OPERATOR`, `VIEWER`), session-epoch instant revocation, and secret-redacted audit logs.
   - Responsive Desktop & Mobile Web UI with Day/Night themes and 4-locale parity (`繁體中文`, `简体中文`, `English`, `日本語`).

---

## Project Modules

| Module | Description |
|---|---|
| `platform-common` | Shared domain models, `SecretCipher` (AES-256-GCM), `KeytabMaterializer`, and Plugin SPI contracts |
| `platform-cluster` | Environments, multi-cluster registry, physical coordinate probers, and Kafka/HBase/Doris/Flink security factories |
| `platform-datasource` | Environment-scoped Kafka, HBase Lookup/Sink, and Doris datasource registry |
| `platform-job-ops` | Cluster ops health telemetry, Flink job submitters (Session REST / YARN / K8s), and workload service identities |
| `platform-feature-center` | AI feature dialogue, deterministic Groovy/Python compiler, script security validator, backfill dispatcher, and online reconciliation |
| `platform-data-explorer` | Multi-cluster Kafka UI, HBase browser/SQL, and Doris 4.2/5.0 read-only SQL explorer |
| `platform-server` | Spring Boot 3.3 control-plane server, RBAC security filter chains, user/audit APIs, and Flyway V1–V3 schema migrations |
| `flink-dynamic-runtime` | Flink 2.3 dynamic streaming engine with Groovy sandbox, dimension fan-out, and zero-restart HBase dimension lookup |
| `offline-backfill-runner` | Standalone HTTPS + mTLS Python offline backfill execution worker |
| `platform-ui` | React 18 + TypeScript + Vite + TailwindCSS console |
| `deploy` | Docker Compose, Helm chart (`bdp-platform`), Linux systemd packaging, and YARN/CDH deployment guides |
| `projects/onchain-sentinel` | **Flagship Strategy Showcase**: Real-time Solana & Ethereum DEX On-Chain Risk Sentinel & Early Alpha Radar (historical Doris 6-factor backtest + Kafka live swap crawler + HBase liquidity-risk hot lookup + Flink 2.3 T0 stitched streaming features) — see [`projects/onchain-sentinel/README.md`](projects/onchain-sentinel/README.md) |

---

## Quick Start

1. **Configure Environment Variables**:
   Copy [`deploy/docker/.env.example`](deploy/docker/.env.example) to `.env` and configure `BDP_MYSQL_*`, `BDP_SECURITY_MASTER_KEY` (32-byte key), and initial `BDP_ADMIN_USERNAME` / `BDP_ADMIN_PASSWORD`.
2. **Build Frontend & Backend**:
   ```bash
   cd platform-ui
   npm install
   node --test --test-isolation=none tests/review-contracts.test.mjs
   npm run build
   # Copy platform-ui/dist/* into platform-server/src/main/resources/static/
   cd ..
   mvn clean package -DskipTests
   ```
3. **Run Control Plane**:
   ```bash
   java -jar platform-server/target/platform-server-1.0.0-SNAPSHOT.jar --server.port=18080
   ```
   Open `http://localhost:18080` in your browser.

---

## License

This project is licensed under the [MIT License](LICENSE).
