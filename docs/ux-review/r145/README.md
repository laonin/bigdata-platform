# R145　帶歷史資料的 V6 → V7 升級實驗

**隔離結果**　H2 2.2.224 與 MySQL 9.7.1 都能保留歷史資料、重複遷移及安全拒絕無依據的舊實例。**相容性警告仍在**。本專案的 Flyway 提示已測至 MySQL 8.1，9.7.1 的結果只適用於這次實測組合。

起點為 R144 `65a8509e9de94b9211c477bc6ea44f1db1597452`，含 R138 `8b521aa` 與 R139。只在新建的 bdp-qa-r145 執行。沒有更動產品後端、遷移 SQL 或既有資料庫。R123、既有 Worker、現場服務和其他工作樹都未參與測試。

## 操作員恢復辦法

1. 在調度運維的實例清單查找 **SKIPPED**，核對原因 `UPSTREAM_PLAN_UNVERIFIED`。舊週期缺少可證明的上游版本時，不要用現行 Cron 反推。不代表上游已失敗，也不代表較早的成功可替代。
2. 記下任務、原發佈版本、時區與業務時刻，查上游目標及先前寫入。指定原實例重跑會保留原版本和依賴，無法證明時預覽和直接送出都會收到 HTTP 409。沒有自動改成另一種重跑。
3. 若已確認允許採用**目前發佈版**，有權限者關閉重跑視窗，從「補數據」建立新計畫，核對任務、業務日期、級聯範圍、版本及實例數，確認後才可提交。按日補算可能包含多個時刻，無法接受額外寫入時應停下核對。若必須重現舊版，缺少版本證據時沒有自動恢復途徑。
4. 預覽後又有新版本時，重新預覽。已有相同時刻的未結束補算時，先查現有批次，勿重送。所需上游仍在執行時應繼續等待。

## 升級與行為對照

使用真實 Flyway 遷移 V1–V6，載入合成歷史後再遷至 V7。兩引擎各用兩個獨立空庫，分別測順利升級及故障。資料時間為 UTC。

| 檢查 | H2 與 MySQL 的實測結果 |
|---|---|
| 資料保留 | 5 個任務、6 份發佈快照、4 筆週期實例、1 個待物化批次、1 次既有嘗試與日誌。逐欄比較 8 張離線表，包含依賴、版本摘要和計畫原文。首次只執行 V7，再跑 0 項，兩次資料相同，沒有猜測或回填任何綁定 |
| 舊 CRON | 03-01 10:15 的 T-1 缺依據，10:00 在跑，00:00 已成功。舊實例安全跳過，0 次派發。即使原上游稍後成功仍維持 v1 與原原因。無歷史依賴的普通任務正確入列 |
| 已確認的 V6 補算 | 02-29 至 03-01，48 個每小時上游和 2 個每日下游。上游已改為 v2 每日零時，舊計畫仍按 v1。當期成功、前一日 23:00 未完成時仍等待。23:00 成功後重建服務即入列。未檢查批次全部完成 |
| 實際手動入口 | MockMvc 經 BatchController、交易代理、BatchService 及 GlobalExceptionHandler。原實例的 preview 與 submit 均拒絕且資料不變。另按日期預覽 v1，改發 v2，舊指紋提交 409，原資料不變。重新預覽 v2 共 1 筆，提交成功，重送同一計畫 409，未新增批次 |
| 恢復及去重 | 新補算僅在 10:00 真正成功後入列。再建隔日 v2 週期，核對唯一上游 v1 綁定。兩輪重建服務、物化、釋放與帳本認領後，普通任務、舊批次下游、新補算、隔日週期各 1 次。連同原上游共 5 個不同實例、5 次嘗試。第三次遷移仍為 0 |
| 故障注入 | V6 後故意設置同名異構表。V7 建表失敗，歷史含成功 SQL V1–V6 和失敗 V7 各一次。再次遷移仍被拒，既有 8 表及衝突表標記保留。未做 repair、清庫或手改 Flyway 歷史。現場遇此情形須停止換版並由維運核對備份、衝突表來源及遷移歷史 |

[原始輸出摘錄](results.txt) · [升級及恢復測試](../../../platform-server/src/test/java/com/bdp/offline/Upgrade145Test.java) · [隔離 MySQL 測試](../../../platform-server/src/test/java/com/bdp/offline/Upgrade145MysqlIT.java)

### 歷史資料來源

[confirmed-v6.json](../../../platform-server/src/test/resources/r145/confirmed-v6.json) 來自本地 `861e849` 的 BatchService，Git blob `004bdbd81e2f3ecb04efe228e2ecb02e5a296aee`。本樹暫編時只改類名並移除 Spring 元件註冊，使用 H2 的 V6 結構，按合成任務 4、包含下游 5、兩天、並行 2 呼叫 preview 和帶指紋的 submit。擷取批次表內尚未物化的原始計畫，不含 history。已移除暫編類別。正式回歸直接載入此固定資料，無需舊分支。任務用本版 TaskService 在 V6 結構建立，歷史實例、舊嘗試與日誌為合成列，沒有啟動舊版完整服務。

### 發現的產品缺陷

原版遇到 HTTP 409 與 UPSTREAM_PLAN_UNVERIFIED 時，重跑助手提示檢查網路或讀取權限。[紅測](red-ui.txt) `8763b2d` 保留了確認只預覽一次、零提交的原始失敗。隨後另開本地 `fix/r145-upgrade-recovery`，修正 `8518e00` 僅對此狀態與錯誤碼提供四語引導，不顯示底層錯誤，403 或其他碼維持原處理。英文渲染真實 BackfillWizard，合成回應與 MockMvc 的拒絕相同。四語另驗訊息函式。未測完整瀏覽器、登入、RBAC 攔截器及生產帳號。

### 測試過程與回收

- H2 初稿兩處呼叫漏傳 CRON 槽位，修正編譯。首次故障驗證把 Flyway 自動建立的 TABLE 記錄也列為遷移，預期 6 得 7。改以 SQL 類型逐筆比對版號 1 至 6。最終升級兩項及既有 OfflineSchemaTest、V3SchemaFlywayValidateTest 合計 **6/6**。
- MySQL 首次正向通過，第二個 schema 的檢查看見第一個 schema 的 V7 表。修正測試為只讀目前 schema 的 metadata，換全新 mysqld 重跑 **2/2**。舊版遷移亦有整數顯示寬度棄用警告。
- 回環 56047、59888 的自建程序均正常退出 0，兩次臨時目錄均已移除，事後核對兩埠沒有監聽。隨機設定獨立 CA、短期測試身分及本機動態埠。MySQL 僅在本次建立的兩個資料庫操作，測試連線核對 PID、埠、資料目錄、schema、使用者、伺服器版本和 TLS CA。測試用的關閉帳號只負責回收。
- 前端初跑 60/61，修正後 **62/62**，TypeScript 無輸出檢查通過。未派發至任何 Worker，沒有實際任務寫入、外部服務、長時間浸泡、節點混版或災難復原認證。

## 複跑

使用全新測試工作目錄及空白測試環境，不帶現場設定或資料庫參數。JDK 17、Maven 3.9.6、已備妥的離線依賴、Windows Python 3.10 與 psutil，MySQL 9.7.1 安裝於啟動器指定位置。實測使用暫存 HOME、獨立 Maven settings 及離線本機快取，限制兩個邏輯核心。前端依 package-lock 離線安裝。

```powershell
$env:JAVA_TOOL_OPTIONS='-XX:ActiveProcessorCount=2 -Xmx1024m -Dfile.encoding=UTF-8'
mvn.cmd -o -pl platform-server -am '-Dtest=Upgrade145Test,OfflineSchemaTest,V3SchemaFlywayValidateTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
python.exe -I docs/ux-review/r145/mysql145.py
Push-Location platform-ui
node.exe --test tests/offline.test.mjs
node.exe node_modules/typescript/bin/tsc --noEmit
Pop-Location
```
