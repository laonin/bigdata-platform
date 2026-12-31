# R126　叢集編輯的並行變更與引用失效

2026-12-31，本機 detached HEAD 從 `cca1d1b` 僅快轉至 `6407ce4eeff029a06f1e64ef726e4768810d9f38`。參照 `parallel/integration/scope123.html` 的「修改已綁定的叢集」及 `carbon-30.md` 第 26 點。只改叢集編輯、模組內四語提示及專用驗收。未改 API、後端鎖、共用語系、樣式或權限。

## 基線與修正

[原始紀錄](evidence/before.json) 與 [修正後紀錄](evidence/after.json) 分別在隔離重建的靜態站取得。以下數量為每個尺寸各自的實測值。讀取次數從打開編輯器並填入合成變更後開始計算，僅計單一叢集 GET。寫入均由瀏覽器攔截，不會送至後端。

| 競態 | 基線 讀取 / PUT | 修正後 讀取 / PUT | 修正後可見結果 |
|---|---:|---:|---|
| 開頁後他人只改名稱，optVersion 7 → 8，configVersion 仍為 3 | 0 / 1，409 | 1 / 0 | 指出版本變更，保留輸入 |
| 開頁回覆缺 optVersion | 0 / 1，省略版號仍報成功 | 0 / 0 | 無法核對，未送出 |
| 確認前來源 #73 被 #79 取代，總數仍為 1 | 0 / 1，報成功 | 2 / 0 | 顯示 #79，要求重新核對，放棄編輯返回詳情也更新 |
| HTTP 成功只回傳原版本 | 0 / 1，報成功 | 2 / 1 | 回執不足，提示已送出但無法核實 |
| 寫回第 8 版，查回已是第 9 版 | 0 / 1，報成功 | 3 / 1 | 提示送出後有變更，不報成功或自動重送 |

### 畫面對照

| 案例 | 舊畫面 | 新畫面 |
|---|---|---|
| 桌面，名稱並行變更 | [原本依賴 409](evidence/before-1366-changed-before.png) | [送出前擋下](evidence/after-1366-changed-before.png) |
| 觸控，同數量換綁 | [錯報成功](evidence/before-375-replaced.png) | [舊確認失效](evidence/after-375-replaced.png) · [放棄返回](evidence/after-375-discard-refreshed.png) |
| 觸控，缺少版本 | [仍寫入](evidence/before-375-no-version.png) | [阻止送出](evidence/after-375-no-version.png) |
| 桌面，後續已有新版 | [原本報成功](evidence/before-1366-superseded.png) | [提示再次核對](evidence/after-1366-superseded.png) |
| 解除唯一引用後再次確認 | [中間版詳情仍有 #73](evidence/intermediate-1366-stale-registry.png) | [新核對範圍](evidence/after-375-new-review.png) · [儲存返回詳情](evidence/after-1366-reconfirmed.png) |

## 其餘案例與機制

- 每次打開儲存核對框及按確認時，以目前身分、權限與環境讀取叢集和可見清單。以完整 ID 集及作業讀寫對應比對，顯示僅列前三筆。沒有檢視權的範圍標示未知，也不查該清單。有權但 503、結構不全或目標 404，停止本次送出。
- 編輯時的版號不會自動換成他人的新版。缺版號阻擋，合法 0 版仍原值送出。連線變更保留 `verifyNow: true`。真正送出後若遇樂觀鎖 409，僅有一次 PUT。成功回執需符合目標、公開設定、狀態及版號，再查回同一版及可見關聯才顯示成功。
- 覆蓋確認間改版、跨環境回覆、作業失去來源、引用讀取失敗、叢集消失、舊核對晚到與取消、撤銷管理權。失去最後一筆引用時第一次確認沒有 PUT，使用者重新核對 0 筆後明確確認才送一次。兩次核對各讀兩遍，加上寫後一次查回，合計 5 次單筆 GET。
- 寫後引用消失、查回 404、回執雖升版但仍是舊連線值均不報成功。未撤權時異常保留本頁輸入，撤權時既有權限機制移除編輯器。編輯結束後重新整理叢集及可見引用，避免詳情仍展示過期關聯。

## 實測與隔離

- Chrome 159.0.8154.113，1366 × 768 鍵盤、375 × 812 觸控模擬。基線各 5 案，各 5 次模擬 PUT。修正後各 18 案，各 8 次模擬 PUT。基線與修正後的案例集合不同，僅上表五項可直接比較。兩輪未匹配的請求及頁面錯誤均為 0。
- R126 的 6 項單元測試、R107 runner 的 access 9 項、review-contracts 選測 6 項、registry 1 項均通過。TypeScript 與 Vite 生產建置通過，保留既有壓縮後分塊超過 500 kB 警告。未跑全庫測試。
- 四語版面回歸沿用 R113 斷言。原夾具沒有單筆 GET，且成功回執缺少新版本；`regression.ps1` 使用暫存副本、R126 的隨機埠 lab 及可查回的第 8 版成功夾具。桌面 40、手機 56 項版面均通過，含 320 × 360 短視窗。連按、Escape、返回鍵、409 留稿與手動重試通過。R126 競態操作使用繁中，四語提示另以單測檢查。未原樣重跑舊 R107 全部瀏覽器情境。
- 每輪僅開獨占 127.0.0.1 系統隨機埠。基線 57591，中間版 55055、63772，最終版 63901，R113 回歸 57899，均已關閉。瀏覽器使用全新離線 context 並停用 Service Worker，只有本輪靜態檔案可由腳本從回環讀取。API 全部使用合成回覆，未使用開發代理。

## 重跑

從專用工作樹根目錄執行，使用獨享的空白 `docs/ux-review/r83/.local` 暫存位置，依序執行。需 PowerShell 7、Node 24、離線 npm 快取、本機 Chrome 及 R107 runner 使用的本機 Playwright。測試會重寫本輪同名證據。基線由 git archive 擷取指定提交的 UI 白名單，無須切換工作樹。

```powershell
$scenario = (Resolve-Path docs/ux-review/r126/browser.mjs).Path
pwsh -NoProfile -File docs/ux-review/r107/run.ps1 -Phase before -Revision 6407ce4eeff029a06f1e64ef726e4768810d9f38 -Scenario $scenario
pwsh -NoProfile -File docs/ux-review/r107/run.ps1 -Phase after -Scenario $scenario
node --test platform-ui/tests/cluster-edit.test.mjs
pwsh -NoProfile -File docs/ux-review/r126/regression.ps1
```

如隔離整合樹已建置好 `platform-ui/dist`，可直接在 `platform-ui` 下使用下列命令。腳本自行開關隨機埠。

```powershell
$env:BDP_PW="$env:LOCALAPPDATA/npm-cache/_npx/a8a7eec953f1f314/node_modules/playwright"
node ../docs/ux-review/r126/browser.mjs after
```

## 邊界

- 合成競態使用同一瀏覽器依序控制回覆及暫停讀取。未連真實帳戶、叢集、資料庫、作業或主站，未做實機、多帳號或資料庫鎖整合測試。
- `ClusterService.updateCluster` 在持鎖時僅於請求帶有 optVersion 才比對。前端保留原版號，最後一次讀取到 PUT 間的叢集競態仍依賴後端拒絕。資料源與作業清單沒有共同交易版號，讀取之間、最後一次確認與寫入之間、查回之後均可能變更。查回只能發現當下可見差異，不能回滾已接受的寫入，亦無法識別中途變更後又復原的引用。
- 無法推定跨專案或未授權依賴、真正的寫入能力或密鑰值。只比對公開連線物件，不比較密鑰內容。沒有版號前進、重新輸入相同設定、伺服器正規化造成公開欄位不一致等情況可能保守提示無法核實，須查回再決定。沒有自動重送、覆蓋、合併或持久化草稿。
