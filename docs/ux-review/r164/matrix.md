# R164 · #68 切換環境前保護手動特徵需求

F 組原情境為同一位使用者在 default 可編輯，在 lab_b 唯讀。從手動模板輸入「F79 operator note」，不產稿。基線 e010027 以 375×812 和 1366×850 在頂部選單從 default 切到 lab_b，再切回 default，兩次都未提示就遺失文字。這裡覆現的是瀏覽器的切換和草稿行為。API 使用合成回覆，未重跑 F 組的 H2 帳戶流程。

## 修改範圍

手動需求框記住這次編輯的原文，回復到原文或採用另一份模板時解除提示。只有本頁作用域的手動輸入會觸發確認，模板預設值不觸發。入口使用既有 ConfirmDialog，提示只列目前和目標環境碼，不複製需求到對話框。明確捨棄後才進入既有的其他未儲存檢查，因其他檢查取消時仍保留文字。實際切換沿用原本的作用域汰換。授權失效不走自願切換確認，撤權時不保留先前文字或待切換操作。

- 只改主動切換環境時的手動需求文字。未更動驗證或失效方式、401 路徑、生成服務、資料持久化或權限配置。
- 其他欄位選擇、AI 聊天輸入、關閉分頁與主動登出不在本項。命令面板和管理入口使用相同的切換回呼，瀏覽器本輪只走頂部環境選單。未驗證並行後端發布、正式部署或多重未存確認的所有組合。

## 重跑

先在 platform-ui 安裝離線快取套件。以原版 `vite build --outDir ../target/r164/before` 產物執行 `node tests/manual-scope-r164.browser.mjs --before`，基線回環站 64002。設定 BDP_PW 為本機 Playwright 路徑後，修後執行下列命令。

```sh
npm run build
node --test --test-concurrency=1 tests/feature*.test.mjs tests/review-contracts.test.mjs
node tests/manual-scope-r164.browser.mjs after
```

修後 Edge 159.0.4402.78，獨立站 61906 重啟後操作。繁中、簡中、英文、日文，375×812 觸控模擬與 1366×850 鍵盤各四組，8/8 通過。兩個測試站均已由腳本關閉。TypeScript 和 Vite 建置完成（既有大檔提醒），相關 Node 測試 45/45，0 略過。

| 操作 | 修後觀測 |
| --- | --- |
| default 手動模板寫需求，切到 lab_b | 提示列出兩個環境碼，預設焦點保留，無需求正文。Esc 回環境選單，無 lab_b 讀取 |
| 換到清單頁籤再切環境，選取消 | 回模板仍為原文 |
| 明確捨棄後切到 lab_b，再回 default | 唯讀環境無手稿，回 default 是原模板 |
| 輸入後還原至原文 | 切換無多餘提示 |
| 提示開啟時撤權，重新授權 | 對話框消失，沒有自動切換，原稿不回來，兩種瀏覽器 storage 均無手寫樣本 |
| 請求 | 8 組均零非 GET，沒有執行生成或部署 |

| 尺寸 | 原版 | 修後 |
| --- | --- | --- |
| 375 | [輸入](before-375-write.png) · [唯讀](before-375-read-only.png) · [返回](before-375-return.png) | [輸入](after-375-write.png) · [確認](after-375-guard.png) · [唯讀](after-375-read-only.png) · [返回](after-375-return.png) |
| 1366 | [輸入](before-1366-write.png) · [唯讀](before-1366-read-only.png) · [返回](before-1366-return.png) | [輸入](after-1366-write.png) · [確認](after-1366-guard.png) · [唯讀](after-1366-read-only.png) · [返回](after-1366-return.png) |
