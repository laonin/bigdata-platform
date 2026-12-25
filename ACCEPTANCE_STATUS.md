# bigdata-platform 驗收與能力狀態說明（Truthful Status & Capability Ledger）

> 最後更新：2026-12-23
> 本文件嚴格區分 **「凌晨樣例通過（01:16 E2E 樣例）」** 與 **「生產持續可用性（Continuous Availability）」**，並如實揭露目前實作邊界與待辦事項。

---

## 1. 當前能力邊界 vs. 待辦（P3 能力透明度）

| 模組 / 能力 | 現有實作狀態 | 明確限制 / 待辦 |
|---|---|---|
| `FeatureScriptGeneratorService` 雙腳本生成 | **關鍵字規則 + 標準化模板引擎 (`RULE_TEMPLATE_ENGINE`)**：可依候選維度、關鍵字規則、HBase 維表 schema 產出四段式 Groovy 與三段式 Python 腳本，並經 AST 預檢與人工 Code Review 門檻。 | **尚未接入真實大模型（LLM）**：目前不包含外部/本地 LLM API 呼叫；真實 LLM 接線、Prompt grounding 與模型評測列為後續待辦。 |
| 凌晨 E2E 驗收樣例（2026-12-23 01:16） | 樣例覆蓋四大組件啟動、零重啟熱註冊 `dim_fx_rate`、3 個特徵上線、以及 Feature #1（`user_currency_usd_withdraw_sum`）4 條樣本對數零差異。 | **僅代表單次樣例通過，不等同生產持續可用**（見下方待部署與待辦項目）。 |

---

## 2. 巡檢與修復狀態追蹤（P0–P3）

### P0：本機 HBase 服務恢復與 JDK 一致性
- **根因**：2026-12-23 06:56 WSL 系統套件 `openjdk-17` 升級（`17.0.21.0.3` → `17.0.21.1`），舊 HBase 進程於 06:58 WAL 滾動調用 `chmod` 時觸發 `jspawnhelper` 版本不一致而退出。
- **現況**：已於 2026-12-23 11:02 驗證磁碟 `java` 與 `jspawnhelper` 版本一致（`17.0.21.1+2-1-24.04.1-Ubuntu`）後以既有 `start-hbase.sh` 安全恢復；`2181`/`16000`/`16010`/`16020` 正常監聽，`/api/v1/ops/components` 四大組件全數 `UP`，原 BTC 樣例與全部 4 條 F1 紀錄完整恢復且與 Doris 零差異；故障期間（06:58–11:02）Kafka 無新寫入流量。
- **殘留風險（未部署）**：WSL 中 Kafka、Flink、Doris FE 仍為 12/22 23:41–23:49 啟動的舊 JVM（`17.0.21.0.3`）；如需消除其未來調用外部子進程觸發 `jspawnhelper` 異常的風險，須在維護窗口有計劃重啟（本次依規定不停止運行中 Flink 作業）。

### P1：Flink Checkpoint 持久化與 Kafka 續讀
- **已完成（代碼與隔離測試）**：
  - `BdpDynamicFeatureJob` 啟用持久化外部化 Checkpoint（`EXACTLY_ONCE`、`RETAIN_ON_CANCELLATION`、預設 `file:///home/qilin/bigdata/data/flink-checkpoints`）、為全鏈路算子配置穩定 `uid`、並將 Kafka 起始位點預設改為 `OffsetsInitializer.committedOffsets(OffsetResetStrategy.LATEST)`（搭配 `commit.offsets.on.checkpoint=true`、`enable.auto.commit=false`）。
  - `DynamicFeatureComputeFunction` 補齊 Checkpoint 恢復後從 `DATASOURCE_META_STATE` 惰性回填 `HBaseLookupProvider` 的邏輯。
  - `ComputeJobService` 傳遞 Checkpoint/Offset 參數並支援 `savepointPath` 帶狀態重啟。
  - 隔離 Flink 2.3.1 MiniCluster 測試（`CheckpointRecoveryAndIdempotencyTest`）驗證實際磁碟 Checkpoint 寫入、故障恢復與冪等覆寫語義。
- **未部署**：運行中的 Flink 作業（`0b0f0fe417ea8f4ef104c0adfc58dbc6`）依授權要求未停止/重提，仍為舊版 JAR（checkpoint 完成數 0）；需於維護窗口打包新 JAR 並有計劃重提後才會於線上生效。

### P2：其餘上線特徵對數（STDDEV / DoD）與驗收腳本隔離
- **已完成（代碼、隔離測試與線上唯讀核對）**：
  - `FeatureInspectionService` 補齊 7 天滾動 `ROLLING`（`STDDEV_POP`）與 `DOD/MOM/YOY` 跨天分桶環比（含 `prev=0` 除零保護）離線重算 SQL；`FeatureScriptGeneratorService` 修正 `PERIOD_COMPARE` 不再以 raw-SUM 回溯覆蓋 `total_val`。
  - 新增 STDDEV（空集、單樣本、同值、回撤至單/零樣本、多值精度）與 DoD（前日為 0、正/負增長、回撤歸零、跨日缺口）邊界與對數單元測試。
  - `scripts/e2e_live_acceptance.py` 加入強制隔離護欄（須同時提供 `--isolated-env` 與 `BDP_ALLOW_DESTRUCTIVE_E2E=YES_ISOLATED`，且默認拒絕對共享預設庫表清表）。
  - 新增純唯讀巡檢對數腳本 `scripts/live_readonly_verify.py`（零寫入、零清表、零取消作業）。
- **線上既有資料現況（需於隔離重跑或補數窗口處理，本次不修改既有資料）**：
  - **Feature #1 (`user_currency_usd_withdraw_sum`)**：4/4 樣本與 Doris 零差異（PASSED）。
  - **Feature #2 (`user_usd_withdraw_7d_stddev`)**：既有 HBase 值來自凌晨樣例 Kafka 單側 3 筆事件（含未寫入 Doris 的 `tx_late_ignore` 999,000 USD，且未回補 T0 前 7 天歷史樣本），因此與 Doris `fin_ledger` 離線重算存在歷史口徑差異。
  - **Feature #3 (`user_channel_withdraw_dod`)**：既有 HBase 中 `U1002#API` 受舊版回溯邏輯影響被寫入 raw SUM `2500.00000000`（應為環比增長率 `0.000000`），且凌晨樣例僅含單日資料無跨日驗證；新代碼已修復，待下次隔離驗收/部署後重測確認。
