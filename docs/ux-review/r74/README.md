# R74　概覽與清單狀態複驗

從 `57c2319d38c22dd03599c4037b21bc41d28c7e8a` 建立獨立 detached 工作樹。對照同層 `bdp-r71-qa/docs/ux-review/independent-qa71/` 的 `findings.md` 和 `qa71.mjs`。本輪只驗前端讀取與操作，不對全站評分。

## 觀察與修復

| QA71 | 兩種視窗的基線 | R74 複驗 |
|---|---|---|
| O-stale | 08:02 離線、異常 1，被晚到的 08:01 正常覆蓋成異常 0 | [舊樣本抵達後](evidence/O-375-late.png)仍顯示 08:02 離線、異常 1，整列與統計在放行前後一致 |
| O-false-zero、O-probe-message | 首讀 503 時四個統計變 0，通知誤報探測失敗 | [四個統計和篩選計數均為 —](evidence/O-375-503.png)，通知指出讀取失敗，重試成功後顯示 3 項 |
| J-loading-zero、J-false-empty | 初讀出現 0 / 0，503 仍引導新建 | 初讀與[錯誤](evidence/J-375-503.png)均為 —，僅成功空陣列顯示 0 / 0。新建提示依權限顯示，說明建立後另行部署，符合既有 `createOnly` 前端契約 |
| D-false-empty、D-no-create | 503 同時顯示查無資產，無新增權也引導新增 | 錯誤時清單區只顯示錯誤與重試。空陣列依新增能力提示登記或[聯絡管理員](evidence/D-375-empty.png)。搜尋無結果仍可清除條件 |
| C-false-zero | 首讀 503 顯示叢集 0 | [頁籤顯示 —](evidence/C-375-503.png)。補測初讀 —、成功空陣列 0。QA71 重讀後仍可檢視引用並用 Esc 返回 |

概覽的 `refreshOps` 以環境世代及遞增序號判斷是否仍為最新讀取。只有最新請求能更新組件、提供者、頁面時間、錯誤、通知及載入狀態。當有效樣本之後的最新讀取失敗，保留原樣本列和讀取時間，顯示錯誤並將統計標為未知。作業和數據源在失敗時隱藏舊清單，避免把舊內容或空態當成最新結果。註冊清單尚未成功讀取且關聯依賴叢集 ID 時，概覽暫停顯示關聯計數。僅需代碼的關聯不依賴註冊清單。

## 實測紀錄

- [QA71 前後摘錄](evidence/qa71-summary.json)保留瀏覽器、時間、主資產 SHA-256、合成樣本的送出與放行相對毫秒、畫面值和問題標記。樣本時間固定，放行時間不代表服務延遲。
- [R74 補測紀錄](evidence/state.json)逐項記錄靜態 UI 啟停、視窗、語系與結果。桌面 1366×768 亮色與模擬手機 375×812 暗色各跑一輪。繁中、簡中、英文、日文各驗概覽、作業和數據源的初讀、503 與成功空陣列。作業和數據源再驗從空清單重新整理失敗、重試、切換後只剩 API 權限而無按鈕權限。
- 另在兩種尺寸用繁中驗晚到 503、新讀仍在途時舊讀結束、最新 503 後舊成功抵達、重試、切換環境時舊讀在途、叢集空清單、作業與數據源讀取失敗對概覽的影響、叢集關聯失敗及恢復。跨環境允許原有中止機制生效，未強迫瀏覽器交付已中止回應。
- 基線與修復版均通過 tsc、Vite production build（1916 模組）、`access.test.mjs` 9/9、`review-contracts.test.mjs` 選定 6/6。兩次 QA71 均完成 14 條流程，各有 248 次合成 GET、14 次預設 503、64 個觀察點，最大水平溢出 0，無 pageerror 或未允許請求。基線回傳 2，兩種視窗各重現 8 種問題。修復版回傳 0，問題標記為空。
- 最終補測 32/32，656 次合成 API GET，含 56 次預設 503。靜態 UI 先在 127.0.0.1 的 49312 埠啟動並關閉，再以 60499 埠重啟並關閉。各輪提供 133 次靜態內容回應。測試用的兩個埠由系統動態分配，複跑會不同。

## PowerShell 複跑

從 R74 工作樹根目錄分別執行。實測使用 PowerShell 7、Git、Windows tar.exe、Node 24.21.0、npm 離線快取、本機 Chrome 159.0.8154.113 及 Playwright 1.51.1。可用 `-Qa71` 指定同一份原稿，`-Playwright` 指定現有套件目錄。

```powershell
$q = 'docs/ux-review/r74'
pwsh -NoProfile -File "$q/run.ps1" -Baseline
$LASTEXITCODE   # 2，QA71 跑完且重現問題
pwsh -NoProfile -File "$q/run.ps1"
$LASTEXITCODE   # 0，QA71 無發現且補測通過
$env:OPENSPEC_TELEMETRY = '0'
openspec validate track-platform-quality-acceptance --strict
```

[run.ps1](run.ps1) 每次建立獨立的 `.local/<GUID>`。基線從 Git 匯出指定前端檔案，修復版複製此工作樹的相同清單。使用空 npm 設定與 `npm ci --offline --ignore-scripts`，執行 tsc、指定 Node 測試、Vite 正式建置。未啟動 Vite 開發或預覽代理。

QA71 使用原稿的逐位元組副本，SHA-256 為 `ed2bf83aa762c7c7d4eb3809dd3bacc1937f3733cfc6dfbce9b55fc58ef92a40`。該腳本的 `base` 固定寫作 `57c2319`，兩版以建置雜湊區分。原稿的 49471 是虛擬來源，未監聽。原始報告和截圖在當次目錄的 `.local/replay/`，含概覽、數據源、作業、即時整合、資料瀏覽、權限與叢集流程。

修復版 QA71 通過後執行 [state.mjs](state.mjs)。每輪用新 Chrome 及僅綁定 IPv4 loopback 動態埠的靜態伺服器，結束後關閉，再為第二輪重新啟動。Chrome 全程離線，封鎖 Service Worker。Node 僅向本輪靜態伺服器取回允許的頁面、JS 和 CSS。API 全由 Playwright 回填合成資料，拒絕未列路徑及非 GET。補測原始輸出在當次目錄的 `state.json`。每次複跑獨立。本次提交保留前後摘要、補測紀錄及五張代表截圖，臨時建置和其餘圖片已清理。

## 邊界與整合

沒有連線、變更或重啟主站或測試中的服務。未使用真實登入、原站資料、.env、憑證或常駐排程。未驗證實機、後端授權、寫入、啟停作業、真實探測或實體叢集。未執行全套前端測試。OpenSpec 僅登記 R74.1，保留 4.3 未完成。

與 R72 手動整合時，`App.tsx` 的差異集中在 `refreshOps` 和 `ClusterOpsPage` 傳參。四語各自只改 `ops.loadErrorTitle`、`ds.emptyHint`、`jobs.emptyHint`，新增 `ds.emptyReadOnly`。保留其他區塊。
