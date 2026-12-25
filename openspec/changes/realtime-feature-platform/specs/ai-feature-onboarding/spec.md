# Spec Delta

## Purpose

支援用戶透過自然語言定義多維度與複雜統計特徵，由 AI Agent 檢索來源表、候選維度及已註冊 HBase 關聯表元數據，生成高規範化、高可讀性的 Python 與 Groovy 雙腳本，經用戶確認核心邏輯與 Code Review 後寫入 `status = 0` 並自動觸發離線回溯。

## ADDED Requirements

### Requirement: Standardized high-readability script generation with lookup and free dimension combinations
The system SHALL inspect registered Kafka schemas, candidate dimension attributes, Doris offline tables, and HBase lookup tables to generate standardized, human-readable Groovy and Python scripts supporting arbitrary dimension combinations, HBase enrichment lookups, and stateful statistical functions (including YoY/MoM/DoD ratios, variance, and standard deviation).

#### Scenario: Generate multi-dimension withdrawal feature enriched via HBase lookup
- **WHEN** a user requests a feature combining dimensions (e.g., `user_id + currency`) or enriching a financial transaction table lacking currency prices via a registered HBase exchange-rate table
- **THEN** the AI Agent selects valid dimensions from the data source's candidate set, binds the registered HBase lookup metadata, and generates a structured four-stage Groovy script (`filter`, `lookup`, `accumulate`, `postCompute`) plus a standardized Doris Python offline script

#### Scenario: Generate statistical variance, standard deviation, or period-over-period comparison feature
- **WHEN** a user requests statistical metrics such as standard deviation, variance, or period-over-period growth (YoY/MoM/DoD)
- **THEN** the AI Agent maps the metric to built-in Flink stateful accumulators and post-evaluation Groovy formulas with explicit `BigDecimal` precision and null/zero-division guards

### Requirement: Code readability, template standardization, and security pre-flight checks
The system MUST enforce standardized header docblocks, structured code sections, semantic naming, and AST sandbox security rules on all generated Python and Groovy scripts before presenting or persisting them.

#### Scenario: Reject non-compliant or unsafe script during pre-flight check
- **WHEN** a generated or user-edited script violates sandbox rules (such as `System.exit`, raw network/file I/O, or direct unmanaged HBase connection creation) or lacks required template entry points
- **THEN** the platform flags the exact line and rule violation and blocks progression to onboarding

### Requirement: Mandatory user core logic confirmation and code review gate before status zero persistence
The system MUST present a human-readable core logic summary and the formatted Python and Groovy source code to the user for review and explicit confirmation before persisting `status = 0` to MySQL.

#### Scenario: User reviews and confirms generated logic and code
- **WHEN** the AI Agent finishes generating and pre-validating a feature's scripts
- **THEN** the platform displays the structured logic summary (dimensions, filters, HBase lookups, statistical formula, window) alongside reviewable Python and Groovy code, and writes `status = 0` into MySQL only after the user confirms

#### Scenario: User requests revision during code review
- **WHEN** the user requests logic adjustments or edits the previewed code before confirming
- **THEN** the platform regenerates or re-validates the scripts without writing `status = 0` until explicit confirmation is given

### Requirement: Automatic offline backfill after user confirmation
The system SHALL automatically execute the Doris offline Python backfill script immediately after a user-confirmed lifetime or historical-comparison feature is persisted with `status = 0`.

#### Scenario: Auto-dispatch Doris baseline backfill upon confirmation
- **WHEN** a confirmed lifetime or YoY/DoD historical feature is saved with `status = 0`
- **THEN** the platform automatically runs the Python backfill against Doris up to cutoff timestamp `T0`, stores baseline values, and marks the feature ready for Flink hot-loading
