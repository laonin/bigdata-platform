# R159 · 概覽的健康狀態及探測耗時

基線 0686ff95757e912903006d0828365f02424f5419，對照驗收 A #1 和 [OpenSpec 值班頁狀態、探測時間及無樣本條件](../../../openspec/changes/unify-data-development-workspace/specs/data-development/spec.md)。只有概覽前端。未切換、啟用或探測任何實體服務。

## 如何判讀

- 背景探測預設關閉。開啟後 BackgroundOpsProber 預設在一輪結束後延遲 60 秒，可設定。頁面每 10 秒重新讀取的是快取，不是探測。ComponentOpsService 的 checkedAt 是叢集最後一筆探測時間，清單讀取時間另列。
- 本輪採用可檢驗的前端顯示界線，保留三個預設延遲長度供掃描及抖動。依裝置時鐘，滿 180 秒仍納入，超過、無時刻或時間超前逾 5 秒歸未知。此為判讀規則，不保證實際有三次探測。原狀態、探測時間、可核實的舊耗時可在明細查閱，過期不當成當前離線或健康。
- 全環境每組件最後一份近期樣本，耗時須為非負有限數字，失敗也計入。顯示採計數／環境總數，採樣說明分列無時間、過期、時鐘超前及無效耗時，篩選不改平均。只剩 0 ms 顯示 0 ms，無有效樣本則不顯示平均。清單、篩選、拓撲與容量共用時間判定。自動刷新關閉仍會在到期時重新判讀，沒有新增請求。

## 實測

| 情境 | 修前 | 修後 |
|---|---|---|
| 當下 0、30、失敗 150，48 小時前 900，未測 1 | 375、1366 均為 360 ms，健康 3，未知 1，異常 1 | (0+30+150)/3 = 60 ms，採計 3/5。健康 2，未知 2，異常 1。展開確認上次 900 ms，日期從同時分秒區分為 12/29 |
| 只留 0、另加未提供耗時及超前 20 秒 | 零耗時不計 | 平均 0 ms，1/3。未提供耗時不補零，超前歸未知 |
| 手動重新探測過期列 | 無過期分類 | 兩尺寸各一次攔截，結果刷新後健康 3，未知 1，採計 4/5。唯讀角色看不到手動按鈕 |
| 關閉刷新後進入第 181 秒 | 無到期判定 | Edge 375 時鐘前移，Flink 66/96 槽位及 27 ms 都移出當前統計，變成未知，沒有新增清單請求 |

修前 55311、修後 50635、時鐘 59253，均為本機動態回環埠。靜態站啟停再開後讀取合成清單，所有主動探測均攔截，轉發 0 次。四語 × 375 觸控、1366 鍵盤共 8 組。時鐘獨立模式初跑未設合成概覽權限，補齊樣本後以唯讀身分通過。TS、Vite 建置通過，保留既有大分包警告。新 4 項時間與平均單測、舊 5 項狀態／容量／權限回歸通過。

- [375 舊](before-375-mixed.png) · [375 新](after-375-mixed.png) · [375 採樣依據](after-375-scope.png)
- [1366 舊](before-1366-mixed.png) · [1366 新](after-1366-mixed.png) · [1366 採樣依據](after-1366-scope.png)

## 重跑

工作目錄為 platform-ui。安裝離線依賴，BDP_PW 指向本機 Playwright，使用 Edge。基線對照採舊版 dist 加同一測試腳本與 --before，修正後不帶參數。時鐘測試也可用 --clock-only 單跑。

~~~powershell
node node_modules/typescript/bin/tsc --noEmit
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist',emptyOutDir:false}})"
node --test --test-concurrency=1 tests/ops-samples-r159.test.mjs
node --test --test-concurrency=1 --test-name-pattern="^capacity |^inspection and job|^incident and jobs|^triage uses|^cluster probes stay" tests/offline.test.mjs
node tests/ops-samples-r159.browser.mjs
~~~

## 限制

Java 的 ComponentHealthReport.latencyMs 為 long，當前叢集探測會保存該值。若舊資料本來缺欄但序列化時已變成數字 0 且有有效探測時間，前端無法辨識其來源。本輪不改後端或其他頁的判讀。R48 既有整站函式的固定舊日期改為測試當下，以保留原 27 ms、66/96 斷言，不連其固定站；該函式未跑，兩項以獨立回環案例覆核。未測部署自訂探測間隔及真實叢集。
