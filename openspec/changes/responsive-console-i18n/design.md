## Context

`platform-ui` 為 React 18 + TypeScript + Tailwind CSS 3 + Lucide Icons + Vite 5 單頁應用，對接 `platform-server` 既有 REST API（`/api/v1/ops`、`/api/v1/datasources`、`/api/v1/jobs`、`/api/v1/features`）。根據 2026-12-23 Codex UI 評審報告（`Review.md`、`comparison.png`、`proposal-390.html`），現行版本存在手機正文寬度僅 `86px`、作業誤停、遠端開啟 `127.0.0.1` 無效連結、桌面過度裝飾與字級過小，以及缺乏多語系支援等問題。本次變更在完全不動後端與運行中集群的前提下，僅重構 `platform-ui` 並提供獨立本機 loopback 預覽代理以供多斷點與手機端驗收。

## Goals / Non-Goals

**Goals:**
- 在 `320 / 390 / 430 / 768 / 1440px` 五斷點達成零整頁橫滾、無裁切、主要按鈕 `≥ 44px` 觸控區。
- 對齊 Codex 評審視覺方向：冷靜深色基底（`#0d131d` / `#151f2d` / `#182333`）、1px 清晰邊線（`#253447`）、單一主色（`#38bdf8` / `#71d6ff`）、清晰字級層級（正文 `14–16px`，輔助 `12–13px`）。
- 補齊高風險操作防護（停止作業移入「更多」選單 + 二次確認框預設聚焦取消）與遠端訪問 `127.0.0.1` 連結保護。
- 建立零外部依賴的強型別四語 i18n 系統（`zh-TW` 預設、`zh-CN`、`ja`、`en`）與語系感知日期／數值格式化。
- 保留 100% 既有 API 串接與業務能力（組件探針、數據源 CRUD 與連通測試、作業啟動／同步／停止、規則模板特徵生成／微調／預檢／確認／查值／對數）。
- 產出 `platform-ui/dist` 建置產物、本機 `127.0.0.1:18180` 獨立靜態預覽代理與無頭瀏覽器實測報告／前後截圖。

**Non-Goals:**
- 不修改後端 Java 服務、不重新部署或重啟 `platform-server` 或運行中的 Flink 作業。
- 不清空或修改 MySQL / Doris / HBase / Kafka 真實資料，不在實測時呼叫真實寫入或取消作業 API。
- 不更改 Tailscale 設定或新增任何對外公網監聽端口。
- 不在本變更中接入真實大模型（LLM），但須在 UI 中如實標註規則模板引擎能力邊界。

## Decisions

1. **零依賴型別安全 i18n 架構（`src/i18n/`）**
   - 建立 `src/i18n/types.ts`、`src/i18n/locales/{zhTW,zhCN,ja,en}.ts` 與 `src/i18n/I18nContext.tsx`。
   - 採用 `Locale = 'zh-TW' | 'zh-CN' | 'ja' | 'en'`，`zh-TW` 為預設值；`localStorage` key 為 `bdp.console.locale`。
   - 以 TypeScript 型別約束四個字典共享相同 `TranslationMessages` 介面，編譯期保證無遺漏鍵值。
   - 提供 `t(key, params)` 插值、`formatNumber(val, opts)`、`formatDateTime(val)`、`formatRelativeUpdate(ts)`。
   - 選擇零依賴自建 Context 而非引入 `i18next`，避免離線/沙箱環境額外下載套件，且打包體積最小、型別檢查嚴格。

2. **響應式殼層與安全區策略（`App.tsx` + `index.css`）**
   - 桌面/平板（`md:` `≥ 768px`）：左側固定導航 rail（展開 `w-60` / 收起 `w-16`），使用純圖示＋`title` 避免截字。
   - 手機（`< 768px`）：完全隱藏側欄（`hidden md:flex`），頂部顯示精簡 header（品牌標誌、私人網路／連線指示、四語切換器、刷新按鈕），底部固定四項導航列（`md:hidden fixed bottom-0 inset-x-0`），並加入 `padding-bottom: max(0.5rem, env(safe-area-inset-bottom))`，主內容預留 `pb-24 md:pb-8` 與 `px-4 md:px-6`。
   - 嚴格禁止用 `body { overflow-x: hidden }` 遮掩佈局問題；所有卡片與長字串容器透過 `min-w-0`、`break-words`、`break-all`（僅長 ID/端點）與局部水平捲動表格達成真正的零整頁橫滾。

3. **本機管理頁連結遠端防護（`src/utils/network.ts`）**
   - 實作 `isLocalLoopbackHost()` 檢查 `window.location.hostname` 是否為 `localhost`、`127.0.0.1`、`::1` 或 `[::1]`，並以 `isLoopbackUrl(url)` 判斷目標連結是否指向本機迴環位址。
   - 當使用者非本機訪問且連結指向本機位址時，將按鈕渲染為禁用態（`aria-disabled="true"`）並顯示多語系「僅電腦本機可用」標籤，避免手機點擊跳轉失敗或誤導。

4. **作業安全防護與抽屜化表單**
   - `ComputeJobsPage` 首段直接渲染「已納管作業清單」（運行中排前），顯示並行度、Flink 版本、上次成功檢查點（若無回傳欄位明確標示「未知」），以及「同步狀態」與「更多操作（`MoreHorizontal`）」下拉選單。
   - 「停止作業」只出現在「更多操作」選單中，觸發獨立 `ConfirmDialog`（顯示作業名稱、編碼、對實時特徵計算的影響警告，並於開啟時 `useEffect` 自動 `.focus()` 取消按鈕）。
   - 「新建作業」改為右滑／全屏響應式抽屜；`DatasourcesPage` 同樣以響應式表單抽屜承載新建與編輯，桌面端資產列表改為對齊的結構化表格，手機端單欄卡片，並於刪除資產前補上二次確認。

5. **特徵頁資訊層級與規則模板如實呈現**
   - `FeatureStudioPage` 預設聚焦於「特徵清單」，每張卡片直觀展示業務名稱、人類可讀上線狀態、核對狀態（「核對通過／核對異常／未核對」），並提供獨立顯眼的「查值」主按鈕（點擊直接打開 `FeatureInspectDrawer` 的查值分頁），其餘「對數／詳情」次按鈕分開觸達；技術細項（ACK 數、儲存表、維度鍵、腳本）放進抽屜。
   - 「規則模板工作台」分頁取消預設空白半屏審核區：生成草稿前以聚焦表單展示一鍵場景模板與需求配置，生成後才展開左右分欄（桌面）或上下分區（手機）的《核心邏輯確認單》與源碼編輯／AST 預檢區；全站導航與按鈕文案同步為規則模板引擎口徑。

6. **獨立本機 Loopback 靜態預覽代理（`scripts/preview_ui_server.py`）**
   - 以 Python 標準庫（`http.server` + `urllib.request`）撰寫輕量靜態預覽伺服器，固定僅綁定 `127.0.0.1:18180`：
     - `/api/*` 反向代理至 `http://127.0.0.1:18080/api/*`（嚴格限制於本機 BDP API，支援 GET/POST/PUT/DELETE）。
     - 其餘路徑直接提供 `platform-ui/dist/` 靜態資源與 SPA `index.html` fallback。
   - 不改動 `platform-server` 正在運行的 JAR 或 `src/main/resources/static/`，亦不改動 Tailscale 設定。

## Risks / Trade-offs

- **風險 1：未直接替換運行中 `18080` 的內嵌靜態檔** → 依使用者明確指令不重啟後端、不覆蓋無關檔案，改以 `platform-ui/dist` 建置產物與獨立 `127.0.0.1:18180` 預覽代理提供完整可用入口；未來需同步上線至 `18080` 時再於維護窗口複製 `dist` 並重啟。
- **風險 2：本機環境無真實 iPhone Safari 裝置** → 本輪以本機 Edge/Chrome 無頭瀏覽器在 `320 / 390 / 430 / 768 / 1440px`（含 iPhone 14 行動 UA 與裝置像素比模擬）完成嚴格自動化實測與截圖，並於報告明確標註尚待真機 iPhone Safari 實測覆核。
- **風險 3：後端作業 API 尚未回傳檢查點完成數欄位** → 前端依 `Review.md` 要求，在 `job.jobConfig` 或 API 未提供檢查點數值時明確顯示「未知」，不捏造假數字。
