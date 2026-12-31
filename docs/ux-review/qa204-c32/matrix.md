# QA204 C32　協作後的草稿與血緣

基線 `ab72947`。重現使用兩個獨立 Edge 瀏覽器情境、合成身分 A 與 B、同一份記憶體修訂 API。回環站只服務 dist，所有寫操作由測試攔截。每次啟動後先關站並重新綁定，再開始驗收。未連真實帳號、MySQL、Worker 或正式站。原驗收人員的 MySQL 證據與本次瀏覽器測試分開計算。

## 操作與證據

| 檢查 | 結果 |
|---|---|
| 改前 375 / 1366 | A 先開 r3 發佈，B 修改、核對、儲存 r4 並發佈 v2，A 送 r3 收 409，對照後載入 r5。編輯器同步異文時觸發使用者編輯回呼，儲存可用且提示先儲存。依指引存出 r6，confirmed 變 false，發佈回 400。見 [手機](before-zh-TW-375-merge-loaded.png)、[桌面](before-zh-TW-1366-merge-loaded.png)。 |
| 改後同一路徑 | A 載入後仍為 r5，Ctrl+Z 不會撤回載入，Ctrl+S 無 PUT，發佈對話可取消。至此只有 B 存 r3、發 r4，A 發舊 r3。見 [手機](after-zh-TW-375-merge-loaded.png)、[桌面](after-zh-TW-1366-merge-loaded.png)。改後測試將合成任務顯示名改為 QA Collab，程式及步驟相同。 |
| 還原 | 複製同版無變更。另輸未儲存文字後取消複製 v1 保留文字，確認複製只改草稿。識別血緣後取消仍禁止發佈。明確核對並存後才可發 v3，v1、v2 逐欄相同。見 [恢復提示](after-zh-TW-375-merge-restore.png)。 |
| 權限與四語 | 繁中雙人流程、簡中及日文編輯重新核對、英文欠缺管理權限，均測 375 與 1366。無管理權限只能查看，不出現核對送回按鈕。見 [受限角色](after-en-375-restricted-guide.png)。 |
| SQL 對照 | 完整 AST 無警告與依賴差異只取一次預覽，允許確認發佈且不改 confirmed。上游增加時零發佈。預覽後伺服器仍回 LINEAGE_CONFIRMATION_REQUIRED 時只發一次，顯示核對步驟並停用再次發佈。無血緣讀權時不請求預覽，SQL 是否可發佈仍由後端判定。 |
| 既有回歸 | concurrent-drafts 四組，含取消、保留本機稿、另存及過期儲存。assistant-scope 四語各 375、390、1366，驗選區套入和切環境。前端 237/237，tsc 與 Vite 建置通過。 |

新增案例改前 2 組、改後 14 組，分別在 58291、53176，既有雙人回歸在 56461。真實資料庫交易、帳號授權與部署仍待獨立整合複驗，未改後端守衛。

## 重跑

在 platform-ui，使用已安裝的 Edge 與 Playwright。基線要先對基線 dist 執行同一支新增腳本並帶 `--before`。本次版本如下。

```powershell
npm.cmd run build
node --test --test-concurrency=2 tests/*.test.mjs
node tests/lineage-reload-qa204.browser.mjs after
node tests/concurrent-drafts.browser.mjs after
node tests/assistant-scope.browser.mjs after
```
