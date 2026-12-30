# Design

## Context

既有調度來源由獨立組態登記，平台資產只有補全用途。開發服務保留 V6 副本，測試環境採獨立資料庫。

## Goals / Non-Goals

打通可授權的開發資產、來源驗證及任務命名，延續真實作業管理。禁止自動轉交平台秘密、啟動其他環境或降低 Worker 驗證。

## Decisions

平台服務僅投影非敏感欄位，調度服務按環境及來源 ID 配對，與 Worker 設定分別核驗。儲存與執行分開，執行前仍需有效映射和探針。SQL 目標使用後端解析結果，使用者顯式套用。資料集成沿用計算作業的實際表單、狀態與路由。每輪隔離服務先驗收再以成對 JAR 和前端資產熱備切換 18080，保存上版。

## Risks / Trade-offs

實體叢集停機或缺乏專用權限時保留設計功能，禁止真實寫入。長名稱縮短及重名後仍需手動核對。未操作項逐項註明。

錯誤隨欄位修正，依第一個錯誤展開面板。區分解析、任務匹配和連線身份。切換資料庫讓先前請求失效。以實際儲存資料測量手機和桌面佈局。

斷線時僅由同一分頁的 App 在記憶體保留已修改緩衝。重新核對使用者 ID、帳號、環境 ID/編碼、完整有效授權及目錄。登出、換人、換環境或權限變更即丟棄，重新整理無法復原。

沿用服務端修訂鎖。比對本頁與最新草稿，禁止以新修訂號重送過期內容。資產跳轉攜帶環境世代與非敏感座標，重新取得目錄並核對後才能開新稿。大量資料在隔離服務產生，測量互動與呈現成本。

## 官方設計參考與採用範圍

- [DataWorks](https://help.aliyun.com/zh/dataworks/user-guide/data-integration-new-data-studio/) 的統一開發與運維路徑縮短往返。BDP 保留現有特徵規則和發佈條件，避免暗示具備全量 CDC。
- [Databricks](https://docs.databricks.com/aws/en/sql/user/sql-editor/write-queries) 的計算資源選擇和授權物件瀏覽讓上下文靠近 SQL。BDP 明示庫和映射，禁止自動選第一個集群或自動啟動。
- [Redshift](https://docs.aws.amazon.com/redshift/latest/mgmt/query-editor-v2-query-run.html) 的連線、資料庫及頁籤分工適用於多稿。BDP 頁籤使用修訂檢查，不宣稱共用 Worker 連線。
- [AWS Glue](https://docs.aws.amazon.com/glue/latest/dg/job-editor-features.html) 的下方預覽適合對照程式。BDP 將參數預覽與已執行日誌分開，未執行時不產生模擬結果。
- 來源清單以中性分隔和單一開發動作為主。IDE 將來源、操作、程式、輸出分層。概覽優先顯示異常實例，保留來源與運維去向。每輪用上一輪同內容的亮色簡中、暗色繁中截圖驗收。

### 產品原型第二版
- R18 依 [Linear](https://linear.app/changelog/2026-03-12-ui-refresh) 減弱導覽，將偏好收進帳戶。參考 [AWS Glue](https://docs.aws.amazon.com/glue/latest/dg/view-job-runs.html) 與 [Databricks](https://docs.databricks.com/aws/en/jobs/monitor) 用狀態過濾和按需詳情分離巡檢、拓撲、作業。未知獨立計數，拒絕把未採樣當健康或故障。僅以真實綁定建立作業鏈路。
- R19 依 [Carbon](https://carbondesignsystem.com/components/data-table/usage/) 對齊表頭與列高，[Cloudscape](https://cloudscape.design/patterns/resource-management/view/split-view/) 按需顯示詳情。常用開發入口直接可用，次要變更仍需授權和確認。驗證跨環境、切庫和錯誤恢復。
- R20 同步七模組頁首、層級與鍵盤路徑。沿用舊網址、在頁記憶體、逐輪同環境證據，不持久化 SQL。獨立驗收仍決定是否繼續。


R18 複驗重現舊版工作台進入新路由時整頁白屏。優先插入 R19，原 R19、R20 順延至 R20、R21。每個動態模組獨立攔截渲染失敗，保留已掛載的工作區。不得自動刷新或持久化未存內容。允許另開同源當前路由、取消重載和返回原頁。測試明確區別單一分包中斷與跨版本實測。


R22 以同一對話框處理兩個 SQL 瀏覽器的範例、歷史及表格帶入。顯示來源、預設取消、Escape、回復焦點；不取代瀏覽器離頁事件保護。核對結果資產的用途與不可開稿條件。


R22 補充。複驗時確認切到概覽再回到數據瀏覽會無聲還原預設 SQL。只在目前分頁內，按使用者、環境代次與完整授權集合保留已開啟的 SQL 元件。切頂層模組、瀏覽器上一頁不重建元件，隱藏時不掛載非 SQL 探索器。明確登出或切環境提示後清除，授權失效直接卸載，不得攔阻撤權。
