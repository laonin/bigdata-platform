# R158 · Kafka 目的地與授權

E 組 #58、#53、#56，基準 722639c。資料瀏覽者在 deposits 編輯訊息，轉到 withdrawals 後按送出。原版兩個尺寸皆攔到 withdrawals 路徑攜帶 deposits 的內容和分區。另以相同權限清單模擬 403，群組提示網路問題、叢集提示與 503 相同。獨立 E/ui.mjs 在回環 54152 回報四個差異，修後 52733 回報空清單，授權提示亦另加斷言。

- 明列環境碼、叢集名稱及 ID，送出時再列 Topic。新目標無預填的可送內容，範例只作佔位文字。訊息的 Key、Value、Headers、分區在同一頁記憶體按環境、叢集 ID、登錄位址、主題分開。沿用 App 原有身分、環境世代與權限的頁面識別，沒有持久化。
- 送出時同步鎖定原目的地，回應只解除該目的地。只有符合主題、分區與非負 offset 的成功收據才清除原稿。換頁後舊收據不切回舊主題。拒絕後保留稿件，不自動重送；未知結果提示先回查。未包含 Kafka broker 冪等保證。
- 403 請核對權限，503 仍可檢查連線或重試，200 空資料顯示空態。無寫權不提供兩種寫入入口。既有後端授權未變。

| Edge 159.0.4402.78，觸控模擬 375×812 及鍵盤 1366×850 | 前後結果與證據 |
| --- | --- |
| 切主題、返回 | [375 前](before-375-switch.png) · [後](after-375-switch.png) · [返回](after-375-return.png) · [1366 前](before-1366-switch.png) · [後](after-1366-switch.png) · [返回](after-1366-return.png)。四欄皆空且不能送，返回四欄一致 |
| 建立 Topic | [375 前](before-375-create.png) · [後](after-375-create.png) · [1366 前](before-1366-create.png) · [後](after-1366-create.png)。顯示 lab / EAST (east)，Escape 可關閉 |
| 消費組拒絕 | [375 前](before-375-groups.png) · [後](after-375-groups.png) · [1366 前](before-1366-groups.png) · [後](after-1366-groups.png)。403 → 503 → 200 空，三者可區分 |
| 叢集清單 | [375 拒絕](after-375-inventory-403.png) · [失敗](after-375-inventory-503.png) · [1366 拒絕](after-1366-inventory-403.png) · [失敗](after-1366-inventory-503.png) |
| 切叢集、錯分區、送出中切主題 | east → west 同名主題不帶入，返回 east 原稿仍在。無效分區 12 禁用。兩次手動提交僅送至 east/deposits 分區 1。第一次 403 保留，第二次延遲回覆成功後只清除原稿。唯讀角色無建立與發送入口 |

## 重跑

在 platform-ui 離線快取安裝後執行 `npm run build`，通過 TypeScript 和 Vite（既有大檔警告）。BDP_PW 指向本機 Playwright，執行 `node tests/kafka-destination-r158.browser.mjs after`。繁中、簡中、英文、日文各兩尺寸共 8 組通過。基準另將 722639c 產物置於工作樹 target/r158/before，帶 --before 驗證誤送，繁中兩尺寸。回環 55507、58132，腳本結束關站。全部請求採攔截合成回覆，無真實建立或投遞。未覆蓋真實權限更新、同名主題刪除再建立、同位址實體替換與兩個環境間的實體叢集，API 沒有 topic UUID。頁面重整後不恢復稿件。
