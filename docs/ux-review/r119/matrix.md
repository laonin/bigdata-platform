# R119　數據開發 → 即時整合 → 返回設計

基線為 R116 `4ef53502df75a35201b7257dbbd33eca24f03313`。確認專用樹乾淨、detached HEAD 7b792cb 為祖先後快轉。依 Carbon 21、22 核對 [R92](../r92/matrix.md) 與 [R96](../r96/matrix.md)。R92 已攔截交接時的第一次結構改變，R96 已保護來源切換與跨稿返回。本輪測第一次攔截之後，同一 ID、叢集和版本下的映射是否仍可信。

## 從入口重現

從 `/offline-tasks` 點即時整合，確認 URL 為 `/offline-tasks?view=integration`。編輯合成未存設計 Map WIP，選 Kafka #71 v1、HBase #72 v1 和 region、user_id。只準備與核對表單，未提交。觀測作業與返回設計是頁面導覽。

|檢查|修正前|修正後|
|---|---|---|
|進入設計|[1366](evidence/before-1366-entry.png) / [375](evidence/before-375-entry.png)|[1366](evidence/after-1366-entry.png) / [375](evidence/after-375-entry.png)|
|region 從 STRING 變成 LONG，資產仍是 v1|[1366](evidence/before-1366-type.png) / [375](evidence/before-375-type.png) 第一次被攔下，但同頁稱映射核對通過，仍能保存和重試|[1366](evidence/after-1366-type.png) / [375](evidence/after-375-type.png) 明示新舊型別，未確認前保存與準備都停用，改選其他欄位也不會放行|
|再次準備|[1366](evidence/before-1366-retry.png) / [375](evidence/before-375-retry.png) 沒有確認型別就能進入作業表單|[1366](evidence/after-1366-review.png) / [375](evidence/after-375-review.png) 明確採用新型別後才能進入。[1366](evidence/after-1366-returned.png) / [375](evidence/after-375-returned.png) 返回後保留未存名稱、端點和兩個欄位|
|region 消失|[1366](evidence/before-1366-missing.png) / [375](evidence/before-375-missing.png) 畫面只剩 user_id，重選後仍無法保存。切換來源提示仍列出隱藏的 region|[1366](evidence/after-1366-missing.png) / [375](evidence/after-375-missing.png) 可等候恢復或移除指定映射，保留 user_id。移除後欄位恢復也不會自行勾回|
|暫時不可用|基線未測|[來源停用 1366](evidence/after-1366-source-down.png) / [375](evidence/after-375-source-down.png)，另見 [目標未驗證 1366](evidence/after-1366-target-down.png) / [375](evidence/after-375-target-down.png)。另測清單 503，均阻擋保存與交接，資料恢復並重新整理後原選擇仍在|

- [修前紀錄](evidence/before.json) 的 passed 表示成功重現預期缺陷，secondOpened 是核對表單文字。修後 [完整紀錄](evidence/after.json) 的 canRetry、canSave 均為 false，所有 posts 為空。
- 修後於 1366×768 亮色滑鼠及 375×812 暗色觸控模擬操作繁中、簡中、英文及日文，包含暫時不可用、觀測返回、核對受影響欄位、從作業表單返回及取消切換來源。另測 Escape 取消新建、取消重開保留未存名稱、重開 r1 後仍辨認型別變更。英文加驗 [320×640 型別](evidence/after-375-320-changed.png) / [已移除候選欄位](evidence/after-375-320-missing.png)。
- 僅在本地設計及表單核對快照附上已選欄位的型別。未改後端、App、工作區邊界或啟動參數。未存設計留在原分頁。舊版設計缺少歷史型別，只能以第一次解析到的相符來源作為比較起點，不自動寫回。未提供型別或已非候選的欄位不再當作可選。
- 資產恢復需重新整理。沒有偵測尚未讀取的遠端變動，也無法保證核對到執行間的原子性。維度仍須另帶入特徵規則，未驗證真實儲存、引擎、作業、資料寫入、瀏覽器崩潰復原或實體手機。

## 重跑

於隔離整合樹的 **platform-ui** 目錄執行，使用已建置的 dist、Node 24、Chrome 與本機已快取的 Playwright。測試會更新本輪同名證據。以下使用本機實跑的套件路徑。

```powershell
$env:BDP_PW="$env:LOCALAPPDATA/npm-cache/_npx/a8a7eec953f1f314/node_modules/playwright"
node ../docs/ux-review/r119/browser.mjs after
node --test --test-concurrency=1 tests/integration.test.mjs tests/stream-library.test.mjs tests/stream-mapping.test.mjs
```

[驗收腳本](browser.mjs) 共用 [R92 lab](../r92/lab.mjs)，每輪先獨占檢查 127.0.0.1:18183。埠衝突由系統分配回環埠。全新離線瀏覽器只讀本機靜態檔，API 均攔截，僅允許合成 GET，任何寫入請求均使驗收失敗。基線需使用 R116 靜態產物並以 before 作參數。

## 實測回歸

- 在本樹的忽略目錄，以 R107 白名單建置器分別建置 R116 及修後 UI，關閉並重啟靜態站，工作目錄為含 dist 的臨時 UI 副本。TypeScript、Vite 與 16 項既有檢查通過。Vite 仍報部分分塊超過 500 kB。
- 整合與設計庫既有 8 項、[新增映射測試](../../../platform-ui/tests/stream-mapping.test.mjs) 3 項通過。
- [R92、R96 回歸摘要](evidence/regression.json) 使用原劇本的臨時副本分別重啟，不覆蓋舊證據。R92 原劇本有點擊送出以測拒絕的步驟，均在唯讀核對時中止。兩個尺寸均沒有非 GET 請求。各輪實際均使用 18183 且已關閉。
