# R134 獨立 QA · 數據開發的實時集成

R131 `f7d96346980739cd68009f2002abec35e985b6cd`，全新 detached 工作樹 bdp-qa-r134。僅更新 [瀏覽器驗收腳本](../../../platform-ui/tests/integration.browser.mjs) 和本目錄。直接複製指定的 R131 dist，入口指向 `index-DNfhy-lI.js`，主資產複製前後 SHA-256 皆為 `AE2021E3223EBE339810668B2A7B5334C6B300584E3E62D2CCE5434F22E9CCFA`。未重建或修改產品。

## 先重現，再核對行為

依據 [R96 來源切換](../r96/matrix.md)、[R119 映射](../r119/matrix.md) 以及 OpenSpec [數據開發](../../../openspec/changes/unify-data-development-workspace/specs/data-development/spec.md) 的實時集成設計工作區、本機具名設計、發佈曾被拒絕、成功及等待實例、區分拒絕與讀取失敗情境。三處失敗均有現行行為依據。本輪沒有確認新的產品缺陷。

| 實際操作與失敗 | 核對結果和新斷言 |
| --- | --- |
| [原腳本第 95 行](initial.txt) · [繁中 375](images/initial-zh-TW-375.png) | 在批次輸入 SQL，進入集成，選 #92 → #5、勾 channel、儲存並重新載入。改選 #80，確認窗仍在，舊腳本立即要求 channel 已清空。R96 要求等待決定。現在驗證對話框內兩個端點版本和受影響欄位，待決與取消時保留資料，明確確認後才檢查清空。 |
| [修正來源流程後的英文 1366](images/initial-summary-en-1366.png) | 舊正規式要求先排隊再成功。[實例分頁](../../../platform-ui/src/pages/offline/instancePages.ts) 依 ID 降序。測試資料仍按 #41 到 #44 提供，畫面必須按 #44 到 #41 呈現。逐列配對 ID、狀態及該列摘要。成功列還須同時顯示異動 2 列、查詢與產出列數未知。 |
| 運維頁尋找原發佈回執逾時 | [R99](../r99/matrix.md) 與 [useOffline](../../../platform-ui/src/pages/offline/useOffline.ts) 限原任務編輯範圍。手動重讀清單成功後仍須有 #6 r2、403 及同一請求編號，離開編輯區必須隱藏且運維頁不能洩露編號，返回批次必須恢復，不能再次發佈。[重讀後](images/zh-TW-375-refreshed.png) · [運維](images/zh-TW-375-instances.png) · [返回](images/zh-TW-375-receipt.png) |

## 操作驗收

1. 批次鍵入 `SELECT 6655`，Enter 開啟集成。確認 URL、初始空來源、準備停用與排除離線來源 #85。Space 勾選 channel，儲存 QA Ledger。回到批次核對 SQL，瀏覽器返回並重新載入核對映射與結果庫。保留頁籤數、字級、水平溢出及手機交接鍵位置檢查。
2. 改名 Ledger WIP，改選 #80，點「繼續編輯」保留未存名稱、#92、#5 和 channel。[取消後](images/zh-TW-375-kept.png) 再切換並確認，[同名欄位也清空](images/zh-TW-375-cleared.png)，儲存、準備部署及規則交接均停用。重選 user_id 後恢復可用。模擬 #80 v1 的型別由 LONG 改為 STRING，重新整理須列明新舊型別並再次停用三個動作。恢復 LONG 後重新整理，保留未存編輯。重開原稿時 Esc 保留 WIP，第二次明確確認恢復 QA Ledger、#92、#5 及 channel。
3. 準備部署只查看來源與結果庫，返回後交接規則確認 #5 及 channel。再返回後規則入口停用，觀測不開新作業表單，返回設計後模擬 #92 v1 → v2，禁止自動選取和準備。命令面板重開，唯讀時無儲存、準備和規則操作，撤銷來源讀取後移除集成入口及設計。
4. 合成 #6 r2 的發佈確認須有輸入、輸出表及兩次裝置時區 GMT 偏移。Esc 後發佈 POST 0 次，第二次按確認後攔截 1 次 r2 並回 403，頁面不得顯示原始錯誤。完成回執、運維摘要及返回測試後仍僅 1 次。每組意外寫入及頁面錯誤皆為 0。

## 執行結果

四語各兩種尺寸均執行上述完整路徑。舊腳本僅英文桌面跑的命令面板、權限、發佈與摘要檢查也涵蓋八組。見 [最終日誌](after.txt)。

| 語言 | 尺寸 | 來源確認 | 重選 | 型別變更 | 發佈核對 | 返回原稿 |
| --- | --- | --- | --- | --- | --- | --- |
| zh-TW | 375×812 | [通過](images/zh-TW-375-switch.png) | [通過](images/zh-TW-375-remapped.png) | [通過](images/zh-TW-375-type-change.png) | [通過](images/zh-TW-375-confirm.png) | [通過](images/zh-TW-375-receipt.png) |
| zh-TW | 1366×768 | [通過](images/zh-TW-1366-switch.png) | [通過](images/zh-TW-1366-remapped.png) | [通過](images/zh-TW-1366-type-change.png) | [通過](images/zh-TW-1366-confirm.png) | [通過](images/zh-TW-1366-receipt.png) |
| zh-CN | 375×812 | [通過](images/zh-CN-375-switch.png) | [通過](images/zh-CN-375-remapped.png) | [通過](images/zh-CN-375-type-change.png) | [通過](images/zh-CN-375-confirm.png) | [通過](images/zh-CN-375-receipt.png) |
| zh-CN | 1366×768 | [通過](images/zh-CN-1366-switch.png) | [通過](images/zh-CN-1366-remapped.png) | [通過](images/zh-CN-1366-type-change.png) | [通過](images/zh-CN-1366-confirm.png) | [通過](images/zh-CN-1366-receipt.png) |
| en | 375×812 | [通過](images/en-375-switch.png) | [通過](images/en-375-remapped.png) | [通過](images/en-375-type-change.png) | [通過](images/en-375-confirm.png) | [通過](images/en-375-receipt.png) |
| en | 1366×768 | [通過](images/en-1366-switch.png) | [通過](images/en-1366-remapped.png) | [通過](images/en-1366-type-change.png) | [通過](images/en-1366-confirm.png) | [通過](images/en-1366-receipt.png) |
| ja | 375×812 | [通過](images/ja-375-switch.png) | [通過](images/ja-375-remapped.png) | [通過](images/ja-375-type-change.png) | [通過](images/ja-375-confirm.png) | [通過](images/ja-375-receipt.png) |
| ja | 1366×768 | [通過](images/ja-1366-switch.png) | [通過](images/ja-1366-remapped.png) | [通過](images/ja-1366-type-change.png) | [通過](images/ja-1366-confirm.png) | [通過](images/ja-1366-receipt.png) |

## 複跑與限制

從已有指定 dist 的獨立工作樹，以 platform-ui 為工作目錄。使用本機 Node 24.21.0、Playwright 1.62.1、Edge 159.0.4402.78。也可在腳本後加一個語言代碼單跑該語言兩個尺寸。

```powershell
$env:BDP_PW="$env:USERPROFILE\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\node_modules\playwright"
Get-FileHash .\dist\assets\index-DNfhy-lI.js
node --check tests/integration.browser.mjs
node tests/integration.browser.mjs
```

每個案例均使用全新隔離瀏覽器內容。Playwright 直接回應文件、靜態資產及合成 API，沒有靜態站或監聽埠。原版虛擬來源為 127.0.0.1:49466，修測過程的虛擬埠為 61224、57630、56659，最終為 56374。新版會隨機取回環來源，拒絕跨來源請求。截圖輸出到 `../target/stream-shots`。合成預覽與血緣查詢也是 POST，與發佈計數分開。

375×812 為暗色、觸控模擬，搭配滑鼠及鍵盤，1366×768 為亮色桌面。未覆蓋實體手機、其他瀏覽器、其他尺寸、真實授權與儲存、成功發佈、實際 SQL、作業、排程、Worker 或外部服務，也未重跑 R96、R119 的全部獨立劇本。
