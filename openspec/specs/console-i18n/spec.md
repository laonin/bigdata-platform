# console-i18n Specification

## Purpose

定義平台控制台全局四語（繁中、簡中、日文、英文）即時切換、偏好持久化、全介面翻譯覆蓋與後端業務識別原樣保留及本地化數值時間格式規範。

## Requirements

### Requirement: 全局四語切換與偏好持久化
系統 SHALL 內建四種完整介面語系：`zh-TW`（繁體中文／台灣，系統預設）、`zh-CN`（简体中文）、`ja`（日本語）、`en`（English）。頂部導航列在手機與桌面端 MUST 均提供可觸達的語系切換器。當使用者切換語系時，系統 MUST 立即更新全站可見文字、寫入 `localStorage` 持久化保存，並同步更新 `document.documentElement.lang` 與 `document.title`；重新整理頁面後 MUST 保持上次所選語系。

#### Scenario: 預設載入繁體中文並切換四語後刷新保持
- **WHEN** 使用者首次開啟平臺（無既有偏好）並依序切換至 `zh-CN`、`ja`、`en`，隨後在 `ja` 下重新整理頁面
- **THEN** 首次預設顯示 `zh-TW`；每次切換後導航、頁面標題、按鈕、狀態與表單標籤即時更新；刷新後仍維持 `ja` 且 `<html lang="ja">`

### Requirement: 全介面翻譯覆蓋與後端原樣保留邊界
系統 SHALL 翻譯全部四個主頁面、側欄與底部導航、所有表單標籤與佔位符、提示 Toast、二次確認對話框、狀態文字、空態文案、前端錯誤訊息以及內建場景預設模板。系統 MUST 保持後端回傳業務資料（如資產代碼、特徵名稱、端點、日誌訊息）、Groovy/Python/SQL 源碼與使用者手動輸入內容原樣顯示，不進行破壞性改寫。

#### Scenario: 切換英文與日文後確認框與查值結果保持清晰
- **WHEN** 使用者在 `en` 或 `ja` 語系下開啟作業停止確認框或特徵查值抽屜
- **THEN** 所有按鈕、標籤、警告說明與狀態皆以所選語系顯示，而 `featureCode`、`compositeKey`、Flink Job ID 與 Groovy 源碼保持後端原值

### Requirement: 依語系格式化日期時間與數值
系統 SHALL 透過 `Intl.DateTimeFormat` 與 `Intl.NumberFormat` 依據目前所選語系格式化所有日期時間（最近巡檢時間、特徵更新時間、對數時間）與數值（延遲毫秒數、基準值、增量值、總值、對數誤差），並在表單與清單數值欄套用 `tabular-nums` 對齊。

#### Scenario: 不同語系下數值與日期格式化一致
- **WHEN** 使用者於 `zh-TW` 與 `en` 之間切換檢視概覽最近更新時間與特徵查值數值
- **THEN** 時間字串與千分位數字依對應語系規則渲染且不出現 `NaN` 或 `Invalid Date`
