# feature-inspection-validation Specification

## Purpose

在特徵平臺提供已上線特徵的狀態與規範化腳本代碼檢視、按單維或複合維度鍵查詢 HBase / Doris 最新特徵值，以及與 Doris 離線重算結果的自動化對數校驗。

## Requirements

### Requirement: Inspect online feature status, standardized scripts, and multi-dimension values
The system SHALL allow users to inspect a feature's lifecycle status, review its active Python and Groovy source code, and query live feature values from HBase or Doris using single or composite dimension keys.

#### Scenario: Query composite-dimension feature value from HBase or Doris
- **WHEN** a user opens an online feature (`status = 1`) keyed by `["user_id", "currency"]` and queries `user_id = "U1001", currency = "BTC"`
- **THEN** the platform displays the active standardized script version, last update time, and the latest feature value stored in HBase or Doris

### Requirement: Reconcile online feature values against Doris offline recalculation
The system SHALL compare live feature values stored in HBase or Doris against independent Doris offline recalculations across sampled dimension keys within a configurable tolerance.

#### Scenario: Reconciliation passes within numeric tolerance
- **WHEN** a user triggers verification on sampled dimension keys and all differences between online values and Doris offline recalculation are within tolerance
- **THEN** the platform marks the verification run as `passed` and logs the verification report

#### Scenario: Reconciliation flags mismatched dimension keys
- **WHEN** one or more sampled dimension keys exceed the configured tolerance
- **THEN** the platform marks the verification run as `failed` and reports each mismatched composite key with online value, offline expected value, and delta
