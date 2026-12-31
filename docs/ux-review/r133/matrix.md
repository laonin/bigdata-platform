# R133 · Carbon 08　知識清單問答後取回完整需求

基準 `f7d96346980739cd68009f2002abec35e985b6cd`。實時特徵設計者想先查現有指標，再決定是否取消「只看成功」。重打原句容易遺漏三日、逐筆換匯或最大值。這次沿用 [R95 的撤銷確認](../r95/matrix.md)，保持 [R125 的未套用狀態攔截](../r125/matrix.md)。沒有把狀態碼解讀為成功，也沒有改變產稿、授權或上線流程。

## 重現與對照

實時特徵 → AI 對話，選合成 Kafka 與 HBase 結果庫，送「我需要统计最近3天用户出金的最大折U金额」，核對三個 UTC 日與逐筆折算。返回後問「目前有哪些已上線特徵？」，再加「只看成功」。測試來源包含未核實值義的 `order_state`、`is_success`。四個畫面使用同一中文需求及知識問題，最後一句用各畫面語言。

| Edge 操作 | 基準觀察 | 修正後實測 |
|---|---|---|
| 繁中 375 × 812 觸控模擬 | [編輯後重送只取得四字](before-zh-TW.png) | [未產稿及撤銷入口](after-zh-TW-scope.png) → [原句與取代警告](after-zh-TW-confirm.png) → [輸入框取得焦點](after-zh-TW-refilled.png) → [另送後的新稿](after-zh-TW-redrafted.png) |
| 英文 1366 × 768 桌面 | [只有英文追加條件](before-en.png) | Enter 開啟，[預設焦點取消](after-en-confirm.png)，Escape 或取消保留換行及首尾空白，另選確認後[完整原文待送](after-en-refilled.png) |
| 簡中 375 × 812、日文 320 × 568 觸控模擬 | 只有補充語 | [簡中](after-zh-CN-confirm.png)、[日文](after-ja-confirm.png) 均看得到取消條件可能納入未成功出金、原句、覆蓋提示和兩個操作。窄屏可捲動對話。 |

## 驗收矩陣

| 層級 | 路徑與觀察 |
|---|---|
| R95 相鄰回歸 | 原瀏覽器腳本未改，四語通過。相鄰完整需求可回填，單句含限制不提供捷徑，換來源入口消失。 |
| R125 原六輪 | 4 組各 1 次建會話及 6 次送出。第 3 輪可核對第一輪原句，之後輸入 [order_state=1](after-zh-TW-code.png)、改成 7 天都沒有撤銷入口。這三輪共 12 次回覆維持 `NEEDS_CLARIFICATION` 和 `USD_WITHDRAWAL_SUCCESS_PENDING:3`，草稿、意圖及編譯請求均空。 |
| R133 另開同場景 | 第一版先勾選匯率同意。第三輪被攔後輸入兩行未送文字。預設取消，Escape、取消、確認三次操作新增 **0 POST**，確認只填原句且無審稿面板。另按送出只增加 **1 POST**，同一會話 `expectedTurnCount=3`，回傳不同 ID 的 r1，匯率同意未勾選。 |
| 歷史重載 | 第 5 輪再問清單，從歷史選回同會話，載入含原稿的合成明細。第 6 輪追加成功，MockMvc 提示可核對第 4 輪文字，但頁內記錄已清空，實測無入口、無草稿。 |
| MockMvc 和 H2 | 原稿 GET 為 404。連續兩次純清單問答可核對。混入天數或代碼的問題即使被知識庫回答也不能跨越。另測原稿被修訂、原句不完整、代碼、改天數及混合條件，均無回填。 |
| 前端單元與程式核對 | 拒絕來源或結果庫版本變動、換工作、跳輪、不同會話或範圍、查無版本、非規則或非知識提供者、日數不同、腳本編輯及額外錯誤。App 依使用者、環境及權限設定頁面 key，頁內核對記錄只含輪次和識別資訊，未寫入歷史或瀏覽器儲存。換真人帳號與實際撤權未操作。 |

伺服器在廢止草稿前檢查所有者、環境、會話、原稿 r1、綁定及完整語義。中插只接受在既有上下文內可逐輪核實的整句特徵清單問答，含知識庫提供者和一致的原意圖。特徵代碼詳情、模糊提問、超出可證明上下文或缺版本證據時不提供此入口。前端另比對服務回傳的來源和結果庫版本及頁面當前綁定。歷史讀取不能建立回填資格。

## 重跑與限制

JDK 17、Maven 離線快取、Python 3、Node 24、既有前端依賴與可解析的 Playwright。以工作樹根目錄為起點，`R72_CHROME` 指向本機 Edge，`BDP_PYTHON_EXE` 指向 Python。只在測試程序設定，未調整系統環境。基準在父提交的 R125 第三輪截圖後另點 `ai-turn-edit-3`，確認輸入僅為補充語且請求仍為 4 次。前後各自重新建置並啟停。

```powershell
$env:PYTHONUTF8='1'
$env:GOMAXPROCS='2'
Set-Location platform-ui
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist-r125'}})"
node node_modules/typescript/bin/tsc --noEmit
node --test tests/feature*.test.mjs
Set-Location ..
mvn.cmd -o -pl platform-server -am "-Dtest=AiFeatureDialogueTest,UsdWithdrawalRuleTest,FxParityTest#withdrawalDaysEndAtEachKeysLatestEligibleEvent+maximumUsesConvertedAmountPerEventBeforeAggregation" "-Dr72.browser=r125-after" "-Dbdp.python.executable=$env:BDP_PYTHON_EXE" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dfile.encoding=UTF-8" test
openspec validate realtime-feature-platform --strict --no-interactive
```

隔離範圍為 127.0.0.1 上由系統分配的靜態站和 MockMvc 橋接，H2 記憶體庫與測試身分。只有建立對話及送出單輪兩條 POST 經真實服務實作，歷史 GET 及目錄等使用合成回覆。R125 套件加上本輪回歸，保留原套件名和打包目錄。模型替身收到推論呼叫即拋錯，瀏覽器流程後斷言正式特徵為 0。未連主站、外部模型或真實資料庫，未做部署、真機輸入法或跨裝置驗證。

基準首兩次啟動分別遇到 Chrome 臨時設定檔與 Python 路徑問題，改用 Edge 臨時設定檔並只在測試子程序指定 Python，重新跑通。加入歷史負例後首跑在歷史頁失敗，測試替身漏傳 `unsupportedConstraints`，已對齊 `toSessionResponse` 並重跑，未延長逾時或跳過斷言。圖片來自基準與修正後第一輪四語對照，最終輪另驗歷史重載及預設焦點。

| 階段 | MockMvc 橋接 | 靜態站 |
|---|---|---|
| 基準環境兩次排錯 | 54105、61796 | 54109、61801 |
| 基準實測 | 49465 | 49466、65274 |
| 修正後四語對照 | 58234 | 58236、58644 |
| 歷史測試資料缺欄 | 50145 | 57221、50291 |
| 最終回歸 | 56926 | 56929、61867 |

最終 Vite 建置及 TypeScript 檢查通過，保留既有大型分包提示。前端 18/18，Maven 82/82（規則 49、金額與窗口 2、對話 31，含兩套瀏覽器流程），兩套各四種語言共 8/8。OpenSpec 嚴格驗證通過。全部程序結束後核對表中 16 個臨時埠，剩餘監聽 0。
