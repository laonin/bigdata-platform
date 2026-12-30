# R83 · Carbon 13 作業提交與查回

基線為已核對的乾淨 detached HEAD `9d0a030`，依指示切換到 `1238aa9f4a1d4a4794ecb088f81cbb00d0610b1a` 後復現。只改作業 UI、讀取和提交的中止訊號、四語與測試。未修改 R80 驗收產物。

## 雙尺寸驗收

Chrome 159 無頭模式。1366×768 使用滑鼠，375×812 使用 Playwright 觸控與深色主題。每輪重新建置、啟動隔離靜態站、開全新離線瀏覽器，再關閉站點。每次啟動前以獨佔綁定檢查 127.0.0.1:18183，前後均空閒，未改埠。合成 API 完全在瀏覽器路由中攔截。僅由 Node 從該回環埠取白名單靜態資源。兩份紀錄包含請求、斷言取值、埠與關站結果。

|情境|R80 [紀錄](evidence/before.json)|修正後 [紀錄](evidence/after.json)|
|---|---|---|
|保存合成作業後扣住回應，以瀏覽器時鐘前進 16 秒|仍在送出，另模擬網路逾時才出現收據|15 秒中止客戶端等待，遲到的成功回應未覆蓋未知狀態。未自動重送|
|關閉再開|新隨機碼，並行度 2、無叢集與綁定|保留 qa_83、QA synthetic、7、Flink 13 SESSION_REST、來源 71、輸出 72，鎖住送出|
|逐次主動查回|原按鈕僅定位清單，讀碼確認|查無、同碼不同並行度、503 都維持未知。第四次 GET 完整相符，顯示已登記 #83 與運行中，可展開該列。整段每尺寸僅一次 POST|
|明確拒絕、執行未知、另一次斷線|未跑|400 留下未提交表單，修正後手動提交 #84，顯示已登記且執行未知。qa_85 斷線後查無，明確確認捨棄草稿，仍封鎖該碼。切到無啟動權限的環境 b 隱藏新建|

|尺寸|逾時前後|重開前後|查回|
|---|---|---|---|
|1366|[前](evidence/before-1366-timeout.png) / [後](evidence/after-1366-timeout.png)|[前](evidence/before-1366-resume.png) / [後](evidence/after-1366-resume.png)|[已登記](evidence/after-1366-matched.png)|
|375|[前](evidence/before-375-timeout.png) / [後](evidence/after-375-timeout.png)|[前](evidence/before-375-resume.png) / [後](evidence/after-375-resume.png)|[已登記](evidence/after-375-matched.png)|

## 複跑

在本工作樹根目錄使用 pwsh、Node 24、已快取的 npm 相依和 Playwright 1.51.1、已安裝 Chrome。run.ps1 只複製白名單來源至本目錄 .local，使用空 npm 設定與離線安裝，限制 CPU 親和性。若快取位置不同，調整 BDP_PW 路徑。重跑會覆寫同名證據，請先保留比對樣本。

```powershell
pwsh -NoProfile -File docs/ux-review/r83/run.ps1 -Phase before -Revision 1238aa9
pwsh -NoProfile -File docs/ux-review/r83/run.ps1 -Phase after -Revision <R83提交雜湊>
openspec validate track-platform-quality-acceptance --strict
```

兩版皆執行 tsc、9 項 access、6 項指定 review-contracts（含四語鍵集合）和 Vite build。before 驗證缺陷確實出現。after 增加查回與拒絕測試。同步調整 create-job.browser.mjs 遺失回應情境以要求先核對保留的草稿才可捨棄，未執行該腳本依賴的原站流程。

## 判定邊界

- V3 的 uk_bdp_env_compute_job_code 約束涵蓋 environment_id、job_code。ComputeJobService 的 createOnly 路徑拒絕覆寫，處理並行插入衝突。維持原請求，不增加遷移。以上為靜態核對，未實跑資料庫、Flink、同步、取消或重啟。
- 查回核對當前授權範圍、環境 ID、精確編碼、名稱、叢集、並行度、輸入輸出 ID 集合與 pollIntervalMs 5000。只能證明匹配的作業已登記，無從歸因哪個用戶端建立或證明引擎執行成功。同碼未查到仍可能稍後落庫。未知時只能再查或明確捨棄本機草稿，同範圍鎖住已送編碼。
- 本頁無另一個獨立運行策略欄位。部署模式隨叢集，資產版本變動沿用原有重核機制。草稿只存同分頁、使用者、環境與權限世代的記憶體，重新載入或切換範圍不保留。未測實機、真實網路時間或跨瀏覽器並行。
