# R73 F4　逐筆折 U 的精度

基線 `57c2319`，獨立工作樹 `bdp-r73-fx`。合成資料已重現 [R64 矩陣](../r64/matrix.md) 與 [F4 風險複核](../independent-qa64/fx-risk.md) 的 MAX 差異。這不能推斷業務表有九位匯率或已有錯帳。

## 計算與規格

- [逐筆折算、衝突和去重要求](../../../openspec/changes/unify-data-development-workspace/specs/data-development/spec.md#L442)與[多日出金要求](../../../openspec/changes/unify-data-development-workspace/specs/data-development/spec.md#L601)要求保留交易、相異率阻斷、先換算再取最大值。[固定率與缺率](../../../openspec/changes/ai-feature-dialogue/specs/deterministic-feature-compiler/spec.md#L17)維持 USD／USDT 為 1、其他缺率為 0。
- [生成器](../../../platform-feature-center/src/main/java/com/bdp/feature/service/FeatureScriptGeneratorService.java)原有 Groovy 對正金額先用 BigDecimal 原值乘，再逐筆 HALF_UP 至八位，這次未改。舊 SQL 在 [FxSql](../../../platform-feature-center/src/main/java/com/bdp/feature/service/FxSql.java) 的 join、amount 先把兩個輸入各轉成 DECIMAL(38,8)，在聚合後才轉八位。前者讓微小匯率歸零、改變 MAX 勝出者，也會合併實際相異的匯率。後者使兩筆半位的 SUM 少一個最小單位。
- 新版預覽／基線與[獨立對帳](../../../platform-feature-center/src/main/java/com/bdp/feature/service/FeatureInspectionService.java)用來源 DECIMAL 原精度比較 MIN/MAX 和相乘。USD／USDT 直接取金額，其他幣種只在缺率時給零，逐筆轉 DECIMAL(38,8) 才聚合。相同匯率重複只合併維表。相異率或 NULL 混值沿用 FX_RATE_CONFLICT 和 NULL，沒有另選一筆，也沒有排除固定幣原有的衝突檢查。COUNT 仍按筆。沒有改來源綁定、過濾、視窗、寫入或 Groovy。
- [Doris 4.x DECIMAL 精度推導](https://doris.apache.org/docs/4.x/sql-manual/basic-element/sql-data-types/numeric/DECIMAL/)給出乘積精度及尺度各自相加。兩個 (38,12) 要 (76,24)，舊兩個 (38,8) 要 (76,16)。在預設上限 38、溢位尺度 6 時，兩例都可能只剩六位。直接改成固定 (38,12) 也會把原可用整數位從 30 縮成 26。
- 對有匯率乘法的查詢，最外層 SELECT 攜帶 `/*+ SET_VAR(enable_decimal256=true, enable_strict_cast=true) */`。依 [Doris 單查詢提示](https://doris.apache.org/docs/4.x/key-features/pipeline-execution-engine/)只作用於本句，無額外 SET 或全域變更。依 [DECIMAL 轉型](https://doris.apache.org/docs/4.x/sql-manual/basic-element/sql-data-types/conversion/decimal-conversion/)縮尺度會捨入，整數位超限由嚴格轉型報錯。正負半位和極值另有下列實測。使用 Decimal256 有額外成本，未量測吞吐。

## 實測與界線

Windows PowerShell，截止 `1700000000000`，交易在截止前 1 ms。舊版 `FxParityTest` 原七項通過，加上三項精度回歸後 10 項中 3 項失敗，退出碼 1。修正後最終 Maven 選跑 `FxParityTest` 10、`FxQualifierTest` 7、`FeatureIsolationIntegrationTest` 10，共 27 項，失敗／錯誤／跳過皆 0，退出碼 0。未累加重跑。

GroovySandboxEngine 實際編譯並執行 filter、lookup、extractMetric，熱查用字串與測試替身，測試以 BigDecimal 按戶合併。預覽取自生成 Python 的 dry_run，對帳由服務產生，兩式在 H2 2.2.224 記憶體庫及獨立 Doris 執行。預覽和對帳在下表各欄內同值。基線最初重現用一小時滾動，修正版用三個 UTC 日桶，所有事件同一毫秒，另測 LIFETIME SUM。未測跨桶。

|合成事件|Groovy|舊 H2|舊 Doris|修正後 H2、Doris|
|---|---:|---:|---:|---:|
|100000000 × 0.000000004 及同戶 USD 0.20，MAX|0.40000000|0.20000000|0.20000000|0.40000000|
|同組 SUM，滾動與終身|0.60000000|0.20000000|0.20000000|0.60000000|
|0.00000001 × 0.5 兩次，MAX|0.00000001|0.00000001|0.00000000|0.00000001|
|同組 SUM，滾動與終身|0.00000002|0.00000001|0.00000000|0.00000002|

[Doris 重放](check.py) 實測 FE、BE 均為 `doris-4.2.0-rc06-2eed2654dac`，預設 `enable_decimal256=false`、`decimal_overflow_scale=6`。最後一次 `--before` 讀取舊版匯出的六條 SQL，與新版共用合成表。另驗新版 20 次查詢，退出碼 0 並清除測試庫。

- (38,12) 六條金額查詢每條比對 14 組固定預期。交換金額與率仍得 0.40，10¹² × 10⁻¹² 得 1，26 個 9 乘 0.000000004 得 400000000000000000.00000000。第九位 4／5／6 得 0／0.00000001／0.00000001。負半位得 −0.00000001。USD、USDT 即使表內有 7、9 仍按 1，零率、缺率、全 NULL 率與空幣按 0。負、零、NULL 金額與 DEPOSIT 排除。
- 六條衝突查詢。重複相同率不增加筆數。追加僅第九位不同的率影響 F4、large、below，另加 NULL 混 HALF 影響 twice。四組各回衝突標記與空值，其他十組不變。首輪測試漏算 below，訂正測試並加入混值案例後重跑。既有 JVM 測試以假游標／儲存替身核對 Python 拒絕衝突、服務 409。
- 兩條超限查詢。10²³ × 10⁸ 超出 30 位整數，MAX 預覽和對帳均為 1105，訊息明示從 decimal(76,24) 轉 decimal(38,8) 算術溢位。H2 三種指標／視窗的兩條 SQL 都取得資料例外。
- 另建 (38,8) 輸入表，六條查詢均保留 30 位整數加八位小數全為 9 的值乘 1，且 0.00000001 × 0.5 得 0.00000001。這組上界只驗 Doris SQL。

## 主審整合注意

- 只證實相同輸入的精確 DECIMAL 欄與本次引擎。需確認實際兩邊來源尺度與版本一致、精度各不超過 38、查詢提示保留且引擎支援。文字、浮點、純整數相乘有不同的隱式轉型或溢位行為。若一端已把第九位存成 0，SQL 無法復原。沒有檢查原站或來源，也未測完整 Flink 視窗、實際 HBase、歷史重算、其他引擎或正式寫入。其他使用同一乘式的統計及期間比較未做完整數值驗收。
- 新生成的 Python 使用新版 SQL。獨立對帳即時生成，既有儲存腳本與既有基線未重寫。舊版結果可能出現差異，須核對來源、腳本與截止點。Python 大值另有下節界線。
- 依分工未改 AI 對話、提示、前端或 OpenSpec。**靜態已知整合缺口**：`platform-server/src/test/java/com/bdp/server/AiFeatureDialogueTest.java` 基線 225–226、558 直接比對已移除的舊 SQL 字串，整合時預期會失敗，未跑該類。請主審與 R72 合併時同步核對固定幣分支 `THEN CAST(t.amount AS DECIMAL(38, 8))`、`fx.usd_rate AS fx_rate`、`WHEN fx.rate_usd IS NULL THEN CAST(0 AS DECIMAL(38, 8))` 與 `MAX(CASE WHEN` 內的 `CAST(t.amount * fx.rate_usd AS DECIMAL(38, 8))`。歷史夾具 `docs/ux-review/lab-lookup52/Lookup52.java` 174、256 也綁舊版字串，未修改或重跑。

## 複跑

在專用工作樹根目錄開 PowerShell。使用 JDK 17.0.10、Maven 3.8.6、Python 3.10、已快取依賴，離線且只使用臨時 Maven 設定。下列 `-Dr73.export=true` 將三組合成輸入、固定預期與生成 SQL 存於模組 target。一般單測無須匯出。

```powershell
$env:JAVA_HOME='<TOOL_ROOT>\jdk\jdk-17.0.10'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:MAVEN_SKIP_RC='1'
$env:MAVEN_OPTS='-XX:ActiveProcessorCount=2 -Xmx768m'
$settings="$PWD\target\r73-settings.xml"
New-Item -ItemType Directory -Force target | Out-Null
'<settings><mirrors><mirror><id>aliyunmaven</id><mirrorOf>*</mirrorOf><url>file:///offline</url></mirror></mirrors></settings>' | Set-Content -Encoding ascii $settings
mvn -o -gs $settings -s $settings '-Dmaven.repo.local=<TOOL_ROOT>/maven/repo' -pl platform-feature-center -am '-Dsurefire.failIfNoSpecifiedTests=false' '-Dtest=FxParityTest,FxQualifierTest,FeatureIsolationIntegrationTest#fxReview*+namespacedLookupNeedsIndependentDorisMappingAndFullLengthTargetFits+generatedCountStitchesLifetimeOnlyAndRejectsNonAdditiveLifetime+verificationUsesCompiledVolumeAndCurrentTumblingBucketAndResolvedSink' '-Dr73.export=true' test
if ($LASTEXITCODE -ne 0) { throw 'Maven failed' }
wsl.exe -d Ubuntu-24.04 --exec bash --noprofile --norc docs/ux-review/r73-fx/isolated-doris.sh
if ($LASTEXITCODE -ne 0) { throw 'Doris replay failed' }
```

[一次性腳本](isolated-doris.sh)沿用 [R57](../lab-lookup52/R57.md) 的隔離方式。需 WSL Ubuntu 24.04 一般使用者、現成 `~/bigdata/apache-doris-4.2.0-bin-x64`、OpenJDK 17、Python 3、MySQL 8 CLI、CPU 2/3 與非特權 unshare 支援。使用新建目錄、唯讀程式掛載、獨立 PID／網路／掛載空間、無預設路由、180 秒逾時和 RSS 上限。只在該空間以 `mysql --no-defaults --comments` 對空白臨時 FE 的 32730 執行合成資料建表及查詢。結束由命名空間回收程序、清除臨時目錄。未沿用站點設定、資料或憑證。未驗 TLS、實際應用連線池或 Worker。

要比對舊版，可在另一份**自有且可拋**的 57c2319 副本只帶入本次 `FxParityTest.java`，用上述 Maven 命令將測試選擇器換成 `'-Dtest=FxParityTest#rollingMaxKeepsSubCentRates+lifetimeSumRoundsEachProduct+rollingSumRoundsEachProduct'`。舊版預期三項數值斷言失敗，先確認失敗原因。取該副本 `platform-feature-center/target/r73-*.json` 三檔放入新版專用目錄 `target/red/`，在新版成功匯出後替最後的 WSL 命令加 `--before`。舊新 SQL 會在同一組臨時資料執行。只使用本測試匯出的可信檔案。

## 0102eea 後續　Python 基線序列化

**契約。** [生成 SQL](../../../platform-feature-center/src/main/java/com/bdp/feature/service/FeatureScriptGeneratorService.java#L496) 明定 `base_val DECIMAL(38,8)`，最多 30 位整數加 8 位小數。[Java 接收端](../../../platform-feature-center/src/main/java/com/bdp/feature/service/OfflineBackfillDispatcher.java#L133) 用字串建 BigDecimal。[38 位測試表](../../../platform-feature-center/src/test/java/com/bdp/feature/BaselineFenceLiveTest.java#L49)和[20 位測試表](../../../platform-feature-center/src/test/java/com/bdp/feature/StorageAndDispatcherTest.java#L33)同時存在。這是查詢輸出與封裝的上限，不保證每個實體結果表都容得下。

**原因與修正。** `0102eea` 的模擬游標已實測預設精度 28 時，30 位整數與 8 位小數全為 9 會拋 InvalidOperation。[Python 3.10 quantize](https://docs.python.org/3.10/library/decimal.html#decimal.Decimal.quantize) 受運算精度限制。此次只改新生成 Python 共用的基線封裝。每批用獨立 Context，精度 38，沿用八位 HALF_UP 與 JSON 字串。先比較未捨入的絕對值，超出上界即回 `BASE_VAL_OUT_OF_RANGE`，即使只多十億分之一也拒絕。NULL、無效文字、NaN、無窮值回 `INVALID_BASE_VAL`。原有匯率衝突先判定。任何一列錯誤均拋出例外，不回傳部分批次。

**實測。** 先在舊生成器上執行兩個新增案例，外部精度 6 時合法上界失敗，精度 64 時接受 1E30，兩項失敗。修正後選跑 10 項全過，0 跳過，退出碼 0。以假游標執行生成 Python，驗證預設及外部精度 6 下的正負上界、1E20、1E−8、零及正負半位，經 JSON 由 Java BigDecimal 比對數值與尺度。外部精度 64 且停用 InvalidOperation 陷阱時驗證第二列拒絕、衝突優先與呼叫端設定不變。另驗預演零列及目標欄位不變。

**只複跑封裝。** 沿用上方 PowerShell 自設定 JAVA_HOME 至建立臨時 Maven settings 的步驟，接著只執行下列命令。此輪未啟動資料庫、連接 Worker 或寫入目標。SQL、Groovy、派發、寫入程式和舊腳本均未改。上方 27 項與 Doris 數據屬前次提交。

```powershell
mvn -o -gs $settings -s $settings '-Dmaven.repo.local=<TOOL_ROOT>/maven/repo' -pl platform-feature-center -am '-Dsurefire.failIfNoSpecifiedTests=false' '-Dtest=FxParityTest#pythonBaseline*+streamingTrimsBeforeLookupAndCountsEventsRatherThanAmounts,FxQualifierTest' test
```
