# production-ai-console Specification

## Purpose

定義正式單一實例整合部署設定、空組件清單誠實顯示、受控本機 CLI 快速子模型環境級路由與四語響應式 AI 歷史及知識庫前端介面規範。

## Requirements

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

### Requirement: 受控本機 CLI 快速模型切換、環境持久化與漂移同意重簽
系統 SHALL 在受控開關啟用時支援於 AI 特徵工作台選擇白名單內的本機 CLI 供應商（`agy`、`codex-cli`、`claude-cli`）及對應快速子模型，按環境持久化模型選擇，並將外部模型傳送同意與所選供應商、子模型名稱及來源／輸出／查找表版本嚴格綁定。

#### Scenario: 切換快速 CLI 子模型並校驗外送同意與資產版本漂移
- **WHEN** 使用者在當前環境切換受控 CLI 快速子模型，或關聯的來源、輸出庫、HBase 匯率查找表版本發生漂移後再次送出對話
- **THEN** 系統 MUST 要求針對當前供應商、精確 `modelName` 及最新資產版本重新確認 `MAY_LEAVE` 外送揭露同意；缺少同意、子模型名稱不符或資產版本漂移時 MUST 回傳 `412` 且零外部程序呼叫
