# fine-grained-rbac Specification

## Purpose

讓平臺管理員以環境為範圍配置多個角色，將有效權限一致套用至前端與後端，保障既有帳戶可平滑升級、撤權立即生效並保有安全的治理入口。

## Requirements

### Requirement: 舊帳戶遷移
系統 SHALL 保留 Session、CSRF 及服務身份，提供五種預設角色。

#### Scenario: 舊版升級
- **WHEN** 管理員與唯讀帳戶登入
- **THEN** 管理員仍能治理，唯讀帳戶不得新增寫入能力

### Requirement: 環境聯集
系統 SHALL 僅合併啟用的 ALL 與當前環境角色，全局治理限 ALL。

#### Scenario: 跨環境請求
- **WHEN** 開發可寫帳戶請求正式環境資源
- **THEN** 逐項核驗實際環境，不符回傳 403 且整批無副作用

### Requirement: 後端預設拒絕
系統 SHALL 為每個業務端點宣告權限，公開與工作負載入口單列。

#### Scenario: 繞過畫面
- **WHEN** 直接呼叫受保護 API
- **THEN** 未登入回傳 401，已登入未授權回傳 403

### Requirement: 撤權一致性
系統 SHALL 讓所有節點於下一次請求使用已提交權限。

#### Scenario: 另一副本停用角色
- **WHEN** 持原會話再次請求
- **THEN** 無須重新登入即拒絕已撤銷的操作

### Requirement: 管理員保護
系統 SHALL 在同一交易禁止失去最後有效超管或移除自身最後管理權。

#### Scenario: 同時解除角色
- **WHEN** 兩位管理員同時移除對方
- **THEN** 至少一筆回滾並說明如何保留管理能力

### Requirement: 權限矩陣
系統 SHALL 提供角色複製、搜尋、半選、差異、敏感提示與多環境預覽。

#### Scenario: 父級選取
- **WHEN** 僅選取菜單
- **THEN** 不自動附加敏感 API 或腳本權限

### Requirement: 切換環境
系統 SHALL 隱藏未授權路由、頁籤與操作，重新載入有效權限。

#### Scenario: 舊請求延遲
- **WHEN** 切換後收到先前回應
- **THEN** 舊資料與舊操作不得顯示，失權顯示禁止存取

### Requirement: 稽核追溯
系統 SHALL 記錄操作者、環境、資源、變更差異、結果、時間及追蹤碼。

#### Scenario: 操作失敗
- **WHEN** 授權異動遭拒
- **THEN** 仍可查得拒絕原因且不含密碼、金鑰或完整請求
