# Tasks: responsive-console-i18n

## 1. 國際化框架與共用基礎工具

- [x] 1.1 建立 `platform-ui/src/i18n/` 四語架構（`zh-TW` 預設、`zh-CN`、`ja`、`en`），包含型別安全的翻譯字典、`I18nProvider`、`localStorage` 持久化、`<html lang>` 與 `document.title` 同步，以及 `Intl` 語系感知日期時間與數值格式化工具
- [x] 1.2 建立本機迴環位址偵測工具 `platform-ui/src/utils/network.ts`（判斷 `isLocalLoopbackHost` / `isLoopbackUrl` 以於遠端禁用或標示 `127.0.0.1` 管理頁連結）與可重用的二次確認對話框 `platform-ui/src/components/ConfirmDialog.tsx`（預設聚焦取消）

## 2. 視覺規範與響應式導航殼層改造

- [x] 2.1 更新 `platform-ui/index.html`、`platform-ui/src/index.css` 與 `platform-ui/src/components/Toast.tsx`，採用冷靜深色基底、單主色、降噪樣式、清晰字級層級（正文 `14–16px`）與安全區支援，並移除過載漸變與多層邊框
- [x] 2.2 重構 `platform-ui/src/App.tsx`：手機端（`< 768px`）改為頂部精簡列（含四語切換與同步）＋單欄（左右 `16px`）＋底部四項安全區導航；桌面／平板（`≥ 768px`）提供可收合不裁字側欄，並區分載入中／刷新失敗／組件實際離線狀態

## 3. 四頁與詳情抽屜完整重構（保留全部既有 API 與業務邏輯）

- [x] 3.1 重構 `platform-ui/src/pages/ClusterOpsPage.tsx`：首屏呈現四組件在線摘要、最近更新時間、四組件狀態與耗時（異常組件自動排在最前）、可展開詳情（版本／端點／指標／SPI）、遠端禁用本機管理連結與四語支援
- [x] 3.2 重構 `platform-ui/src/pages/DatasourcesPage.tsx`：桌面端改為對齊清單、手機端單欄卡片，窄屏篩選器優化，新增／編輯與 HBase 熱註冊收納於響應式抽屜／彈窗，刪除加入二次確認，保留全部欄位、連通測試與四語支援
- [x] 3.3 重構 `platform-ui/src/pages/ComputeJobsPage.tsx`：運行中作業清單優先呈現（含並行度與檢查點狀態／未知標示），「新建作業」收納於抽屜，「停止作業」移入更多操作選單並強制二次確認（預設聚焦取消），遠端禁用本機 Flink 連結並支援四語
- [x] 3.4 重構 `platform-ui/src/pages/FeatureStudioPage.tsx`、`platform-ui/src/components/FeatureInspectDrawer.tsx` 與 `platform-ui/src/components/CodeViewer.tsx`：特徵列表突出業務名、中文可讀狀態、核對通過／異常／未核對與一鍵查值；詳情抽屜手機全屏無裁切；工作台先呈模板與需求、生成後展開審核並如實標註規則模板引擎，完整支援四語

## 4. 建置、獨立本機預覽與多斷點無頭瀏覽器嚴格驗證

- [x] 4.1 執行 `platform-ui` TypeScript 檢查（`tsc --noEmit`）與正式建置（`npm run build`），確認產出零錯誤
- [x] 4.2 建立並啟動獨立本機迴環靜態預覽代理 `scripts/preview_ui_server.py`（綁定 `127.0.0.1:18180`，僅代理 `/api/*` 至 `http://127.0.0.1:18080`，不改動 Tailscale 與運行中後端）
- [x] 4.3 以無頭瀏覽器（Edge/Chrome）對 `320 / 390 / 430 / 768 / 1440` 五斷點執行自動化實測：驗證四頁與查值抽屜零整頁橫滾、無文字裁切、按鈕可點擊、四語切換與刷新保持、遠端本機連結禁用邏輯、真實唯讀查值，以及 mock 攔截下的停止作業「取消=0請求／確認=1請求」與寫入表單驗證，產出前後對比截圖與測試報告

## 5. Codex 390×844 獨立實測反饋修正與回歸驗證

- [x] 5.1 將資料源新增／編輯、作業新增、特徵查值抽屜與 `ConfirmDialog` 四個 `fixed inset-0` overlay 透過 `createPortal(..., document.body)` 並加上 `!mt-0` 脫離父層 `space-y-5`，確保從 `y=0` 覆蓋完整視窗高度且窄屏底部操作可滾動點擊
- [x] 5.2 精簡 `ja` 首頁健康標題為「すべて正常稼働中」、`en` 為「All systems healthy」，避免 `390px` 單字孤立換行，並移除手機概覽頁重複的刷新按鈕（手機統一保留頂欄單一 `44×44px` 刷新鍵）
- [x] 5.3 重新建置 `platform-ui`，執行針對性瀏覽器測試（驗證 4 個 overlay `top=0`／底部可滾動點擊、`ja`/`en` 單行標題、手機單一刷新鍵與桌面／窄屏零回歸）及 `openspec validate --strict`，更新驗證報告（暫不歸檔）
