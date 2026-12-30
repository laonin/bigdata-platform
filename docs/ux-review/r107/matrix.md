# R107　平台與叢集管理 · Carbon 26

父提交 `c0cafa7725fff5aca4dd1aa5191bdd141e2f0613`，工作樹 `bdp-r74-state`，detached HEAD。核對 2026-12-31 交付清單 Carbon 26 及 [OpenSpec R107.1](../../../openspec/changes/track-platform-quality-acceptance/tasks.md)。以下為前端合成驗收，OpenSpec 4.3 的真實驗收仍未完成。

## 設計依據

- [ClusterService](../../../platform-cluster/src/main/java/com/bdp/cluster/service/ClusterService.java) 的 testAdHocConnection 只用當次輸入，不能據此證明已儲存、已合併既有遮罩密鑰、已通過環境及實體鎖檢查。測試結果只說本次可達性，碰撞優先，錯誤不顯示遠端原文。每次改稿、關閉、撤銷操作權或卸載都會讓舊探測失效。
- createCluster 可在 verifyNow 為真且取得實體 ID 後啟用，也可能成功儲存為待驗證。新建預設不要求驗證或啟用。updateCluster 對在用、封鎖或已綁定數據源的連線變更可強制重驗。修改連線、部署模式或密鑰欄位後，需明確核對並選擇「驗證並儲存」才送出 verifyNow。保留 optVersion 與停用要求，沒有送出 ACTIVE 或變更後端能力。單次測試不作為儲存授權，管理與單次測試仍依各自的既有權限。
- [ComputeJobService.validateBindings](../../../platform-job-ops/src/main/java/com/bdp/jobops/service/ComputeJobService.java) 區分 Kafka 來源與 HBase、Doris 結果庫。只採當前環境可讀清單，直接綁定按 clusterId 與 flinkClusterId，作業讀寫按 datasourceIds、sinkIds 與對應類型的數據源 ID 交集。每類顯示筆數及最多 3 個 ID。缺少授權、讀取失敗或缺少必要欄位時標示未知。專案、其他間接依賴與未載入範圍未知。清單是已載入的快照，沒有全域影響查詢、即時寫入證據或事務性預檢。
- 由 UI 收到的儲存結果須符合環境、代碼、類型及編輯目標 ID。ACTIVE 且有實體 ID 只代表回覆的登記狀態。連通與登記結果都不證明目標可寫。沒有呼叫已登記叢集的驗證啟用端點。

## 證據

[基線紀錄](evidence/before.json) · [修後紀錄](evidence/after.json)。兩次最終執行都先獨占試綁，使用 127.0.0.1:18183，結束 stopped 為 true。Chrome 159 無頭模式，1366×768 亮色用鍵盤，375×812 暗色用觸控模擬，另測 Escape。下表連結依序為 1366、375。

|項目|基線|修後與斷言|
|---|---|---|
|預設驗證、改址|[桌](evidence/before-1366-changed.png) / [手機](evidence/before-375-changed.png) 預勾驗證啟用，改到 beta 仍顯示 alpha 成功|[桌](evidence/after-1366-changed.png) / [手機](evidence/after-375-changed.png) 預設關閉，舊提示清除|
|延遲探測|[桌](evidence/before-1366-late.png) / [手機](evidence/before-375-late.png) gamma 收到 beta 的成功|[桌](evidence/after-1366-late.png) / [手機](evidence/after-375-late.png) 過期成功不顯示，關閉重開也不回填|
|已綁定修改|[桌](evidence/before-1366-edit.png) / [手機](evidence/before-375-edit.png) 直接 PUT|[桌](evidence/after-1366-review.png) / [手機](evidence/after-375-review.png) 核對環境、代碼、可見引用、重驗與風險，取消無寫入|
|離開|Escape 直接丟稿，見基線紀錄|[桌](evidence/after-1366-leave.png) / [手機](evidence/after-375-leave.png) 取消保留，確認才丟棄。另測 X、取消按鈕與從作業頁進管理頁後按返回並選擇留下（[桌面草稿](evidence/after-1366-back.png) / [手機草稿](evidence/after-375-back.png)）|
|單次測試失敗與重試|未測|409、不可達、[碰撞桌](evidence/after-1366-collision.png) / [手機](evidence/after-375-collision.png)，手動重試 [可達桌](evidence/after-1366-reachable.png) / [手機](evidence/after-375-reachable.png)|
|儲存結果|未測|[待驗桌](evidence/after-1366-pending.png) / [手機](evidence/after-375-pending.png)，[啟用回覆桌](evidence/after-1366-saved.png) / [手機](evidence/after-375-saved.png)。勾選啟用後取消核對沒有送出|
|重試與防重|未測|[409 拒絕桌](evidence/after-1366-rejected.png) / [手機](evidence/after-375-rejected.png) 保留表單，再確認才重試。延遲 PUT 期間鎖定確認及取消。[503 未知桌](evidence/after-1366-uncertain.png) / [手機](evidence/after-375-uncertain.png) 提醒先核對，無自動重送|
|可見寫入與停用|未測|[桌](evidence/after-1366-sink.png) / [手機](evidence/after-375-sink.png) 只列本環境結果庫 #73 與作業 #82，排除另一環境數據源 #74。[混合環境桌](evidence/after-1366-mixed.png) / [手機](evidence/after-375-mixed.png) 作業混入 #83 時，App 拒絕整份清單，寫入顯示未知。停用叢集不要求啟用。[缺 sinkIds 桌](evidence/after-1366-missing.png) / [手機](evidence/after-375-missing.png) 顯示未知|
|權限|未測|[管理但不能單次測試桌](evidence/after-1366-unknown.png) / [手機](evidence/after-375-unknown.png) 清單失敗及無作業權限均顯示未知。[唯讀桌](evidence/after-1366-readonly.png) / [手機](evidence/after-375-readonly.png) 不提供新增、編輯、探測啟用入口|

## 本機複跑

從此工作樹根目錄執行。需本機 PowerShell 7、Node 24、已快取的 npm 依賴、Playwright 與 Chrome。[run.ps1](run.ps1) 的 BDP_PW 指向本機已快取的 Playwright，其他路徑請調整該行。腳本只複製 UI 原始碼、建置檔與指定測試到本樹被忽略的 `docs/ux-review/r83/.local/ui`，不複製環境檔。兩次依序執行，避免同時使用同一個臨時目錄。重跑會更新本目錄證據。

```powershell
pwsh -NoProfile -File docs/ux-review/r107/run.ps1 -Phase before -Revision c0cafa7
pwsh -NoProfile -File docs/ux-review/r107/run.ps1 -Phase after
```

- [lab.mjs](lab.mjs) 使用全新離線瀏覽器環境，封鎖 Service Worker。僅靜態檔經 Node 回環站讀取，API 由瀏覽器攔截合成，未列入的請求中止並報錯。埠衝突才請系統選擇隨機回環埠。每輪建立並關閉獨立站，沒有啟動開發代理。實跑分別用 `-BuildOnly` 和 `-SkipBuild` 完成建置、啟站與重跑。
- [browser.mjs](browser.mjs) 的 before 斷言預期缺陷，after 斷言修復。修後每種視窗 7 次單次測試、2 次 POST 登記、2 次 PUT，均為合成。只記錄路徑與核對用的請求欄位，不記連線內容。桌面對話框先確認焦點在取消，再 Tab 和 Enter。繁中跑全流程，簡中、英文、日文核對新建、確認、取消、捨棄以及寬度。
- TypeScript、Vite production build、access 9 項、review-contracts 選跑 6 項（含四語鍵集合）及 registry 1 項通過。基線首次建置跑前 15 項，修後追加 registry 測試。Vite 有超過 500 kB 的既有分塊警告。

## 限制與後續

- 調試中曾因鍵盤焦點尚未就緒而按到取消，後改為等待實際焦點。觸控腳本也曾在初始聚焦前輸入，基於截圖確認字串誤入代碼欄。複跑先等表單焦點就緒，再於返回前後各核對一次連線欄位。未測視窗剛開啟首幀的快速輸入。瀏覽器返回也曾先卸載表單，初次等對話框逾時未結束，依命令路徑精確停止自己的該次測試進程。後改為有時限的對話框斷言，App 在切換前先詢問表單。證據 JSON 僅記最後一次完整執行。
- 沒有連接主站、既有 Worker、真實資料、密鑰、引擎或資料庫。未測真實儲存持久化、實體座標碰撞、鎖重建、授權伺服器、跨環境實際寫入或啟用。合成 GET 清單固定，儲存測的是回覆與重讀請求，不是持久化後端。未跑整套 UI 或原本固定其他埠的 HBase 瀏覽器腳本，保留原斷言並補了離開確認步驟。
- 輸入欄位一經變更再改回原值也會要求重新核對。未測多分頁並發、真實逾時、分頁關閉、瀏覽器前進歷史保留、切環境及操作中撤權。返回時取消會把管理頁放回歷史，可能改變前進清單。未將草稿持久化。結果未知後使用者仍能手動重送，沒有新增後端冪等保證。
- 真實專案影響清單、其他依賴及寫入能力仍須另有受授權的查詢與真實環境驗收。未把 Carbon 26 整項列為已實機放行。
