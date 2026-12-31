# R162 · 從關聯作業回到可見的組件

父提交 f95e643ad835bbb90cc84a02938f05d5dcb23c98。驗收 A #3B，對照 [OpenSpec 的值班返回路徑](../../../openspec/changes/unify-data-development-workspace/specs/data-development/spec.md)。本輪僅處理關聯作業返回時內層捲動位置遺失，不將獨立 QA 的單次統計焦點逾時當成已證實問題。

## 方法

- 全新本機回環站提供靜態 dist，合成當前 24 個 Kafka 組件、資產 #71 與作業 #711、#712、#713。輸入 kafka、選正常篩選，開啟最後一列 KAFKAa，再看失敗的 #711，確認範圍只含 #711 及 #712。返回後核對搜尋、狀態篩選、展開列、焦點及完整可見性。只有開啟前捲至關聯入口，返回後不干預焦點或捲動。
- 手機主欄自身可捲動，window.scrollY 在進出前後都是零，單靠視窗捲動無法回原列。改為記錄入口在視窗的位置，再等作業核對結果進入版面，依當下捲動容器和實際列位置還原。若原位置被頁首或底欄遮住則置中。等待期間已移至其他輸入框，保留新焦點。
- TypeScript、Vite 低資源離線建置。未連主站、帳戶、叢集、作業或真實資料。無寫入與探測。不涵蓋一般計算作業清單跨模組返回、真實裝置瀏覽器或切換帳號。

## 重跑

在 platform-ui 以已安裝的 Node、Playwright 和 Edge 執行。若需指定已安裝的 Playwright 路徑可設定 BDP_PW。基線用同一份腳本在父版 dist 加 --before，修後不加此旗標。

~~~powershell
node node_modules/typescript/bin/tsc --noEmit
node --input-type=module -e "import {build} from 'vite'; await build({envFile:false,build:{outDir:'dist',emptyOutDir:false}})"
node tests/ops-return-r162.browser.mjs
~~~

## 實測

| Edge 情境 | 起始列 y → 返回列 y（CSS px） | 捲動位置 | 驗收 |
| --- | --- | --- | --- |
| 基線繁中 375×812 觸控 | 278.375 → 2847.375 | 內層 2569 → 0 | 焦點在列上卻不可見。[起點](before-375-source.png) / [返回](before-375-return.png) |
| 修後繁中、簡中、英文 375×812 | 278.375 → 278.375 | 內層 2569 → 2569 | 完整可見。[起點](after-375-source.png) / [返回](after-375-return.png) |
| 修後日文 375×812 | 236.875 → 236.875 | 內層 2646 → 2646 | 完整可見 |
| 基線繁中 1366×768 Enter | 471.5 → 471.5 | 文件 875 → 875 | [起點](before-1366-source.png) / [返回](before-1366-return.png) |
| 修後四語 1366×768 Enter | 471.5 → 471.5 | 文件 875 → 875 | [起點](after-1366-source.png) / [返回](after-1366-return.png) |
| 繁中兩尺寸，等待返回讀取時改點搜尋 | 兩次均保留搜尋焦點 | 不強制回原列 | 通過 |
| 繁中 375 → 1366、1366 → 375 後返回 | 返回時分別為 471.5、471.375 | 文件 875、內層 2376 | 兩次焦點列均完整可見 |

- 修後 8 組標準路徑皆保留搜尋、正常篩選、KAFKAa 展開狀態與該列焦點。首次修後測試在英文範圍標籤使用錯誤格式斷言，依英文「2 of 2 jobs」與日文「2 件中 2 件」分流後，另檢查 #712 確實出現，重跑全過。基線及修後成功驗收埠分別為 63035、56452，結束後均無監聽。合成 API 寫入 0。
- TypeScript 與 Vite 通過。主分包 525.53 kB，保留既有超過 500 kB 建置警告。R159 樣本測試 4/4、既有值班相關測試 5/5。

~~~powershell
node --test --test-concurrency=1 tests/ops-samples-r159.test.mjs
node --test --test-concurrency=1 --test-name-pattern="^capacity |^inspection and job|^incident and jobs|^triage uses|^cluster probes stay" tests/offline.test.mjs
~~~
