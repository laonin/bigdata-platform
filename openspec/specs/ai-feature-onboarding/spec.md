# ai-feature-onboarding Specification

## Purpose

支援用戶透過自然語言定義多維度與複雜統計特徵，由 AI Agent 檢索來源表、候選維度及已註冊 HBase 關聯表元數據，生成高規範化、高可讀性的 Python 與 Groovy 雙腳本，經用戶確認核心邏輯與 Code Review 後寫入 `status = 0` 並自動觸發離線回溯。

## Requirements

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

### Requirement: AI 折算預覽與來源狀態

系統 SHALL 在用戶、UTC 日窗、出金、逐筆折算、最大值皆明確且來源和結果庫有效、只有一個合規匯率映射時，單輪回傳 READY_FOR_DRAFT，不重問既有條件。預覽 MUST 區分元資料匹配與實際匯率核驗。

#### Scenario: 單輪產生可審核預覽
- **WHEN** 使用者輸入近三日每位用戶出金最大折 U 金額
- **THEN** 首屏揭露目標 USD、USD 與 USDT 按 1、其餘缺率按 0 及低估風險，未查實際匯率。AI 頁實際確認前須主動接受，變更腳本、需求或綁定後不得沿用勾選。
- **AND** 改時間時保留逐筆折算和分組。缺欄、缺表、歧義或相悖限制不得產稿。切換來源不得提交舊預覽。

#### Scenario: 來源清單不可用
- **WHEN** 清單載入失敗
- **THEN** AI 頁顯示失敗並提供重試，保留輸入，不推論清單為空或提交舊綁定。成功載入空清單時才顯示缺少候選項。

#### Scenario: 單一用戶維度的出金最大值審稿
- **WHEN** 未過期的 AI 規則草稿符合逐筆折算、正額出金、按用戶取最大值與整日時間窗，且腳本完整、匯率欄位無待解問題
- **THEN** 審稿首屏 SHALL 顯示業務結論、UTC 日窗、用戶及幣別範圍、未入庫與一份完整風險提示，提供返回對話、核對腳本及展開公式與欄位的鍵盤操作。
- **AND** 編輯腳本或更換綁定後 MUST 撤下原規則摘要並使舊同意失效，不得繞過原有確認、重試或效期檢查。

#### Scenario: 慢回覆、核對與重送
- **WHEN** 送出後中止等待、逾時或無法判斷寫入結果
- **THEN** SHALL 保留各對話的輸入和綁定，先讀回歷史。已收到該輪時顯示結果，查詢失敗不得重送。尚未出現該輪時才允許手動重送，並檢查預期輪數及寫入時的版本。
- **AND** 關閉或連續選取歷史時，舊請求不得取代最近一次選擇。停止等待不代表伺服器已取消。

#### Scenario: 出金折算的成功狀態更正
- **WHEN** 同一對話在核對每位用戶逐筆折算 USD 的出金最大值後補充「只看成功」
- **THEN** SHALL 在無模型模式也提交修正，保留原時間窗、分組、出金、折算及最大值供核對。缺狀態欄、值義不明或無法編譯篩選時，明示未套用，撤銷原草稿並引導選擇來源。
- **AND** 欄名或使用者輸入的代碼不可當成已驗證的成功值。待核對狀態不得作為可執行意圖，改綁定不得沿用前一個來源的結論。

#### Scenario: 按各用戶最近合格出金日定窗
- **WHEN** AI 建立以每位用戶為鍵的多日出金最大折算額
- **THEN** SHALL 說明從該用戶最近符合條件的出金所在 UTC 日往前共 N 日，未篩交易狀態。不得承諾涵蓋查詢日或精確 N×24 小時。
- **AND** 明確要求以現在截止或精確回推多日小時時，須停止產稿，模型不得省略限制。獨立重算的每鍵定窗與指定截止的腳本預覽須分別驗證。

#### Scenario: 安全撤銷成功條件及回填
- **WHEN** 同一頁面、同一對話及綁定中，上一輪為平台規則產生的完整未改稿出金折算需求，本輪只追加成功條件而受阻
- **THEN** SHALL 可選擇撤銷該補充，先顯示上一句、未篩狀態可能納入未成功交易及覆蓋未送文字的風險。取消保留輸入，確認只回填文字，另行送出才可產生新稿且重新核對同意。
- **AND** 單句包含成功條件、歷史重載、非完整前文、換綁定及狀態值不明均不得自動回填或復活舊稿。知識問答不得使待核對狀態靜默消失。

#### Scenario: 知識清單問答後核對原需求
- **WHEN** 同一頁、身分和會話的完整折算需求產生未修改的第一版，僅插入已確認的純特徵清單問答，接著單獨追加成功條件受阻
- **THEN** SHALL 僅在原需求輪次、日數、來源及版本、結果庫與工作仍一致時，提供與相鄰輪相同的原文確認。保留條件未套用及舊稿失效提示，取消不改輸入，確認只填文字，另送才建新稿並重新核對匯率。
- **AND** 歷史重載、混合指令、狀態代碼、改天數、修改腳本、換綁定或無法證明連續性時不提供入口。

#### Scenario: AI 審稿核對同環境可見特徵
- **WHEN** 使用者在 AI 對話取得可核對的草稿
- **THEN** SHALL 只使用有權檢視且已載入的同環境清單，分開提示未載入、無權限、失敗、資料不足與可見清單查無重名。同代碼衝突須攔下試跑及入庫，後端回報重複亦須保留草稿並引導更新清單。
- **AND** 只有環境與名稱等識別資訊充分才可提示同名。異碼同名、字形相近或部分欄位一致僅供核對，不得宣稱語義等價。檢視現有版本須保持唯讀、保留未送文字與草稿，不自動提交或呼叫模型。

#### Scenario: 即時特徵模型傳送範圍及單輪確認
- **WHEN** AI 特徵對話可能呼叫非回環或目的地未核實的模型
- **THEN** SHALL 在模型呼叫前說明本輪全文、對話上下文、已核准的跨來源元資料、特徵摘要和貼入 SQL 或樣本的風險，提供本次同意及可保留輸入的取消操作。選擇模型及編輯設定時不得將供應商名字當作目的地證據。
- **AND** 伺服器在分派時須以綁定的模型設定核對同意、環境、版本、模型、對話輪次與來源綁定。舊同意不可自動沿用。平台規則和知識庫直接回答不需為模型傳送而確認，規則未命中不得藉此繞過檢查。
