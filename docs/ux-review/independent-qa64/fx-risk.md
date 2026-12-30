# R64 折 U 風險複核 · F4、缺率與衝突

2026-12-30 台北時間，HEAD `53663f55df1ba6d17660acc58a52b985c3e93df7`。本次只讀查核程式、DDL、夾具與既有紀錄。未執行測試、建置、查詢或服務。文中「既有實測」限既有報告所記錄的合成結果，「靜態」為源碼可追溯的行為，「推導」需滿足列出的條件，「待驗」尚無執行證據。行號依上述版本。未檢視任何真實業務表或匯率值。

**F4 建議保留 P1，限定於允許超過八位小數或雙邊精度不一致的來源。** 已有合成反例，無法據此判定正式錯帳。若能證明輸入兩側均強制至多八位、金額與匯率使用相同版本，則該反例在該來源可降級。僅看到 Doris 是八位仍不足以排除 HBase 保留第九位。缺率、查找失敗和衝突另行驗收。

## 1　哪些精度進得來

|證據層級|檔案與行號|能確定的範圍|
|---|---|---|
|既有實測|[R64 矩陣 27–28、45–52](../r64/matrix.md#L45)|常規合成樣本三路 MAX 均為 36。另以 DECIMAL(38,12) 匯率 0.000000004 × 100000000，同戶 USD 0.20，Groovy 得 0.40000000，H2 預覽 SQL 與對帳 SQL 得 0.20000000。高精度數字來自矩陣記載，本輪沒有重跑或核實其執行日誌。|
|靜態 DDL|[壓測夾具 worker.py 94–112](../lab-soak64/worker.py#L94)、[e2e_live_acceptance.py 674–696、797–805](../../../scripts/e2e_live_acceptance.py#L674)|前者金額／率為 DECIMAL(18,4)／(18,8)，結果 (28,8)，fx.currency 為主鍵。後者兩個輸入均為 (24,8)，結果 (38,8)，HBase 按文字寫入。這些 SQL 欄不能原樣保存第九位。主鍵也不能證明其他表或標準化後的鍵唯一。|
|靜態夾具|[FxParityTest.java 99–110、155–192](../../../platform-feature-center/src/test/java/com/bdp/feature/service/FxParityTest.java#L155)、[fx_check.py 48–52](../lab-olap29/fx_check.py#L48)|既有 H2 金額／率均 (38,8)，OLAP 夾具兩者 (20,8)。常規 MAX 用字串金額、模擬熱查，測試內自行取 max。無法覆蓋九位輸入、真實 HBase、完整 Flink 視窗或故障重放。|
|靜態規則|[ui_only_fixture.sql 15、22](../../../offline-backfill-runner/ui_only_fixture.sql#L15)；下文 A 目錄 StructuredIntentValidator.java 90–92、513–515、888–895，UsdWithdrawalRule.java 68–78、143–157|合成 Kafka 金額標示 DECIMAL，維表列出欄名。數值型別判斷可接受 DECIMAL(38,12) 前綴，這一步沒有限制 scale。規則檢查 currency 鍵、唯一候選及單一 usd_rate 欄，未逐列驗值。|
|靜態熱路徑|下文 C 目錄 spi/script/EventRow.java 35–50、spi/lookup/LookupContext.java 32–45；R 目錄 lookup/HBaseLookupProvider.java 285–302、parser/FlatJsonFormatParser.java 23、43、75，parser/CanalJsonFormatParser.java 23、39、65|HBase 值由 UTF-8 文字轉 BigDecimal；金額可由字串轉 BigDecimal，至此未截至八位。因此合成字串九位可達乘法。JSON 數字經預設 ObjectMapper 轉換，不能假定與精確十進位字串相同。真實來源型別、可輸入範圍、倍率及 Doris 算術設定待驗。|

**源碼索引**　以下均相對於 [A 規則](../../../platform-feature-center/src/main/java/com/bdp/feature/ai/service/)、[F 特徵服務](../../../platform-feature-center/src/main/java/com/bdp/feature/service/)、[C 共用介面](../../../platform-common/src/main/java/com/bdp/common/)、[R Flink](../../../flink-dynamic-runtime/src/main/java/com/bdp/flink/)、[U 前端](../../../platform-ui/src/)。

**差異出現的位置（靜態）**　F/FeatureScriptGeneratorService.java 313–340、364 先取原值乘率，每筆 HALF_UP 到八位後參與 MAX。F/FxSql.java 35–51 將金額與率各自先轉 DECIMAL(38,8)，再乘。F/FeatureScriptGeneratorService.java 408–415、493–501 和 F/FeatureInspectionService.java 367–372、438–465 在聚合輸出再轉八位。只統一結果欄位精度無法補回乘前已丟失的位數。同樣的風險適用於高精度金額。即使輸入都在八位內，乘積中間精度、溢位與半位捨入仍須在目標引擎驗證。

## 2　何時看得到缺率和衝突

|階段|靜態判斷與證據|
|---|---|
|草稿與畫面試算|多表、多欄或鍵不符先要求核對，與同一幣別有多筆不同率分屬兩個問題。A/UsdWithdrawalRule.java 68–78、155–162；F/FeatureOnboardingService.java 1380–1404 核對綁定、欄名和離線映射。U/components/RuleExample.tsx 28–44 有 lookup 時顯示折算口徑與日數，六筆原幣樣本不適用。此時不能證明維表有值或無衝突。|
|按預覽／只產生 SQL|F/FeatureScriptGeneratorService.java 68、123、519–534，F/FeatureOnboardingService.java 404–445、500–503、741–748。折 U MAX 是 ROLLING，通過前置檢查後可直接回 DRY_RUN_COMPLETED，無回補派發；正式路徑也走 NONE。LIFETIME 預演另走 dispatcher，生成的 Python 在 dry_run 分支返回 SQL 與零寫入，尚未呼叫 cursor.execute。FxParityTest.java 99–100、179–190 另在 H2 執行取出的 SQL 才看到數值。|
|執行 SQL／正式回補|F/FxSql.java 12–16、35–60，F/FeatureScriptGeneratorService.java 481–513、533–546。幣別去首尾控制字元及空格後按大寫關聯。相同率先合併，交易保留；無匹配或全 NULL 對非美元按 0，USD／USDT 按 1。不同的八位率，或 NULL 混非 NULL，標為衝突。只有通過過濾且命中的組會輸出 FX_RATE_CONFLICT 與 NULL。正式基線遇標記拋錯。ROLLING MAX 不會靠這條回補路徑自動攔截。|
|對帳|F/LiveFeatureStorageAccessor.java 82–91 保留空值鍵；F/FeatureInspectionService.java 159–197、382–395、430–465 先重算，結果含衝突鍵即 409，早於依指定鍵取樣。因此即使只選 A，另一戶 B 的有效衝突也可能中止整次核對。正式對帳容差 0，診斷預設 0.001，兩者不能互代。既有測例見 FxParityTest.java 229–280。|
|即時|F/FeatureScriptGeneratorService.java 287–303、313–340；C/spi/lookup/DimensionLookupRegistry.java 35–40、LookupContext.java 32–45；R/lookup/HBaseLookupProvider.java 173–175、242–302。USD／USDT 直接 1；只按 user_id 分組時空幣按 0，若 currency 本身是維度則空幣先排除。缺鍵、缺欄、非數字、Provider 未命中、查找逾時或異常可沿空結果降為 0。查找逾時有計數和警告。正常命中／負快取預設 60／10 秒，逾時分支未寫負快取。單鍵 Get 取欄位值，無 Doris 多行比較。|
|進入視窗|R/operator/DynamicFeatureComputeFunction.java 1342–1374、1560–1580；R/script/FeatureScriptManager.java 155–182。回傳數值 0 可入桶，全部缺率且其餘條件符合時 MAX 可為 0，與無事件不同。若 Groovy 本身拋錯而 safeLookup 回空，該事件會提前返回。兩種失敗需分開統計。|

## 3　需決策的語意與可自動化案例

下列為**推導與待驗**。建議擴充 FxParityTest 的 Groovy、預覽 SQL、對帳 SQL 三路比對，另用可切換的 LookupContext、假時鐘及 Flink 算子夾具驗狀態。每例固定 UTC 截止、來源版本、幣別、用戶和正金額 WITHDRAW，逐筆記錄折算值、組數、MAX、異常碼與有無寫入。

|優先級|產品決策|最小輸入與驗收判準|
|---|---|---|
|P1|可接受的小數位、溢位與捨入時點|重放上述 0.40／0.20 反例，再對調金額與率；加入第九位 4、5、6、字串／JSON 數字、極大乘積。若上限八位，兩端在計算前明確拒絕超限；若接受高精度，先保留精度再按約定逐筆捨入，三路同值。溢位不可靜默計零。|
|P1|業務缺率與查找故障能否共用零值|A 僅 AUD 5000 缺率、B 再加 USD 7、C 無交易。現行預期 A=0、B=7、C 無組。逐一注入空幣、NULL、空欄、壞值、實際零率、負率、逾時。建議只讓核准的缺率情況計零，分列缺率與故障數；決定是否阻斷或補算，驗第一次失敗後恢復不重複入桶。|
|P1|衝突是按原精度、折算精度還是有效使用範圍判定|EUR 同值重複、1.2 與 NULL、全 NULL、1.2 與 1.3、僅第九位不同各跑一輪。現行 SQL 比較已轉型值，轉後同值會合併。另給 USD／USDT 兩個不同率，SQL 衝突旗標未排除固定率幣，可能阻斷對帳，即時仍取 1。需決定固定率幣是否免查及衝突是否全局阻斷。測指定 A、僅 B 衝突與完全未命中三組。|
|P1|按事件時匯率、查找時匯率或固定快照；撤回如何還原|同戶同桶先入 EUR 100 × 1.2 與 USD 90，率切為 1.3，快取失效後刪除 EUR。正確撤回原貢獻後 MAX 應為 90。R/parser/CanalJsonFormatParser.java 71–89 可產生撤回，算子 1349–1359、1576–1579 再取當次值；R/accumulator/BuiltInAccumulators.java 97–119、137、247–287 按折算值刪頻次。若嘗試刪 130，舊 120 可能殘留。補測改率、逾時變零、UPDATE 前後像及重放，核對原值消失且筆數一致。|
|P1|「近三天」跟隨截止日或每戶最後事件日|截止 D，同戶僅 D−5 有衝突幣交易。F/FeatureScriptGeneratorService.java 484–488、503–506 按截止切窗，預覽 SQL 可為空；F/FeatureInspectionService.java 447–465 及 R/operator/DynamicFeatureComputeFunction.java 1560–1568 按鍵最後有效事件錨定，對帳仍可能報 409。加 D 日有效 USD 後再查。先統一時間口徑，再驗是否過期及何時解除衝突。|
|P2|預覽成功向使用者保證什麼|用未命中、缺率、衝突三套相同結構資料，分別斷言畫面提示、dispatcher 次數、SQL 執行次數與 409。建議顯示「規則已核對，未查驗匯率資料」，另列實際核對的資料時間與覆蓋幣別。|

**放行所缺證據**　只需後續授權人員提供去識別的型別與精度契約、匯率生效與版本規則、目標引擎合成邊界結果。現有夾具不能推斷正式來源一定存在九位匯率，也不能以預覽成功或壓測穩定排除上述風險。
