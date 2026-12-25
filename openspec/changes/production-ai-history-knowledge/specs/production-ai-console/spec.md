# production-ai-console Specification

## Purpose
定義正式單一實例整合部署設定、空組件清單正確顯示及四語響應式 AI 歷史與知識庫前端介面規範。

## ADDED Requirements

### Requirement: 單一正式實例設定與空組件清單誠實顯示
系統 MUST 提供正式 MySQL 單一實例設定檔（`prod-ai`），並修正前端空組件清單之誤導顯示。

#### Scenario: 空組件清單顯示未設定而非 0/4
- **WHEN** 後端尚未配置任何組件實例（`components` 為空陣列）
- **THEN** 系統概覽頁與側欄運行摘要 MUST 顯示對應四語之「未設定／尚無組件資料」，不得顯示 `0 / 4` 或「所有組件運行正常」。

### Requirement: 四語響應式歷史會話與特徵知識庫前端
前端控制台 MUST 支援四語（`zh-TW`、`zh-CN`、`ja`、`en`）與手機（含 `390x844` iPhone）及桌機之 AI 歷史會話管理與特徵知識庫查詢，並建置至獨立目錄 `platform-ui/dist-live`。

#### Scenario: 歷史會話切換、自動恢復、新對話與知識庫搜尋
- **WHEN** 用戶在桌機或 `390x844` 手機端操作 AI 歷史清單、點擊「新對話」、刷新頁面、或切換至「特徵知識庫」搜尋與查看詳情
- **THEN** 介面 MUST 無橫向溢出、刷新或切頁後自動恢復上次會話與草稿、「新對話」不刪除舊歷史，且知識庫可依關鍵字搜尋並展開詳情
- **AND** 建置產物 MUST 僅輸出至 `platform-ui/dist-live`，既有 `platform-ui/dist`、`platform-ui/dist-ai` 與運行中 JAR MUST 保持未變更。
