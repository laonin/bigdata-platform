# R112　重新登入後找回同一分頁的未存 SQL

Carbon 28，基線 `9953fbe`。Edge 隔離靜態站在 127.0.0.1:18181 關閉並重啟，改前 `index-tC57Y0DY.js`，改後 `index-DaMq7FXj.js`。375×812 使用觸控和深色，1366×768 使用鍵盤和亮色。改前為繁中兩尺寸 10 組，改後為繁中、簡中、英文、日文兩尺寸各 5 組，共 40 組。

## 重現與修正

用兩份合成任務 #8、#9 各輸入不同的未存內容。按「重新整理」讓合成目錄回覆 401，應用顯示登入頁。透過登入表單重新進入，不讀取或注入任何現場會話。下表的「頁籤」指工作台內的編輯頁籤，瀏覽器分頁另行驗證。

| 路徑 | 改前 | 改後與判定 | 證據 |
| --- | --- | --- | --- |
| delay，登入後任務清單延遲 | 尚未核對舊稿時可以建立第三份 SQL。舊清單一抵達，剛輸入的新稿消失，僅剩兩份舊稿。 | 等待時顯示核對狀態，不開放將被覆蓋的空編輯器。清單返回後回到原選中的 #9，可在兩份原稿間切換，正文一致。 | [新輸入](before-zh-TW-375-delay-typing.png) · [輸入被蓋掉](before-zh-TW-375-delay-overwritten.png) · [改後等待](after-zh-TW-375-delay-pending.png) · [復原](after-zh-TW-375-delay-restored.png) |
| dismiss，目錄 503，關閉錯誤，再讀取 | 關閉提示後，把尚未載入的目錄當成空清單，重新整理成功仍剩 0 份。 | 提示可關閉，待核對草稿仍留在記憶體。點「重新核對」只讀取清單，兩份均保留。 | [原錯誤](before-zh-TW-375-dismiss-error.png) · [原本遺失](before-zh-TW-375-dismiss-lost.png) · [重新核對](after-zh-TW-375-dismiss-retry.png) · [找回兩份](after-zh-TW-375-dismiss-back.png) |
| delay，伺服器 #9 已由 r9 變 r10 | 原本能比較版本，但復原和版本提示會把桌面底欄推至 y=820–853。 | 保留本頁 r9，手機點儲存或桌面 Ctrl+S 只開比較，顯示 r10 與本頁原文。Esc 關閉後原文仍在。桌面四語結果列下緣 y=757。 | [原桌面](before-zh-TW-1366-delay-overwritten.png) · [新桌面](after-zh-TW-1366-delay-restored.png) · [比較](after-zh-TW-375-delay-compare.png) |
| limited，來源 #85 不再可見，再移除另一筆任務 | 兩份只復原一份，但原提示讓人以為全部成功。 | 區分全部、部分、無可復原。只顯示可用稿，恢復可見性後重開只見伺服器原文，沒把先前剔除的草稿帶回來。 | [舊提示](before-zh-TW-375-limited-partial.png) · [新提示](after-zh-TW-375-limited-partial.png) · [英文](after-en-375-limited-partial.png) |
| scope，登入、撤權、切環境、主動登出與更換身分 | 沿用既有範圍檢查。 | 登入頁無正文。前景重新讀權限撤去編輯按鈕後頁籤清空，加回權限也不復活。取消切換仍保留，確認切換再切回無舊稿。主動登出後同人登入及過期後換人登入均無舊稿。 | [到期](after-zh-TW-375-delay-login.png) · [撤權](after-zh-TW-375-scope-revoked.png) · [另一身分](after-zh-CN-375-scope-other-user.png) |
| source，來源 503、重試，再新增與再次登入 | 保留既有來源核對。 | 讀取失敗不顯示正文，成功後再新增一份。下次同範圍登入時兩份編輯中任務與一份新建稿均可切回，另一個瀏覽器分頁完全沒有這三份稿。 | [三份草稿](after-zh-TW-375-source-three.png) · [日文](after-ja-1366-source-three.png) |

## 契約及驗收邊界

- [App](../../../platform-ui/src/App.tsx) 原有身分、環境、授權快照與登出清除流程不變。[目錄讀取](../../../platform-ui/src/pages/offline/useOffline.ts) 將成功取得任務與來源的狀態，和可關閉的錯誤訊息分開。[Studio](../../../platform-ui/src/pages/offline/Studio.tsx) 只在初次有待復原內容時等待，核對後保留原修訂，沿用任務編號與編碼、來源編號與類型、建立或編輯授權檢查。這項核對不代替執行前的實體連線驗證。
- R112 攔截的非 GET 請求僅限合成登入與登出。其他寫入一律拒絕並令測試失敗。共 **72 次合成登入、8 次合成登出，0 次草稿寫入、執行、發佈或模型呼叫**。GET 包含用來觸發逾時的目錄查詢，以及正常的身分、授權、來源與執行狀態查詢。測試僅記錄環境及路徑，不記登入表單內容。檢查頁面、請求 URL、localStorage、sessionStorage、history.state 和網址均沒有非預期的合成 SQL 標記。
- 只保證同一瀏覽器分頁尚在記憶體時的復原。重載整頁、關閉分頁或瀏覽器崩潰不保證復原。未測真實登入、真實逾時機制、後端資料庫、帳戶或原生手機鍵盤。沒有變更後端、權限、主站或部署。前端建置通過，Vite 仍提示入口分包大於 500 kB。
- [元件測試](../../../platform-ui/tests/studio-history.test.mjs) 含關閉錯誤、目錄和實例讀取分離、同 ID 不同編碼、身分及範圍不符。完整前端 201/201 通過。另跑 [R84 雙視窗](../../../platform-ui/tests/concurrent-drafts.browser.mjs) 4 組與 [R77 選區及環境](../../../platform-ui/tests/assistant-scope.browser.mjs) 12 組。這兩個舊測試的儲存、發佈衝突、助手及查詢也只在測試替身中回應。隔離埠 18181、63003、64071 測完均已關閉，無靜態站寫入或頁面例外。OpenSpec 嚴格驗證通過。

## 重跑

從此工作樹根目錄，使用已安裝的 Node 24、Edge、前端相依套件及 Playwright。若 Playwright 不在標準解析路徑，將 BDP_PW 指向本機已安裝的套件目錄。以下命令不需要真實服務。

```powershell
$env:OPENSPEC_TELEMETRY = '0'
openspec validate unify-data-development-workspace --strict
Set-Location platform-ui
npm.cmd run build
npm.cmd test
node tests/draft-recovery.browser.mjs
node tests/concurrent-drafts.browser.mjs
node tests/assistant-scope.browser.mjs
```

[本輪腳本](../../../platform-ui/tests/draft-recovery.browser.mjs) 使用 [回環靜態站](../../../platform-ui/tests/selection-site.mjs)，禁止轉發，埠被占用時改用系統空閒埠。`--quick` 僅驗繁中兩尺寸。`--before` 僅限搭配改前建置，會斷言上述兩條遺失路徑。