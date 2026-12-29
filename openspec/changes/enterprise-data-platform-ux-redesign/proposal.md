# 工程工作區使用體驗

## Why

在筆電編輯 SQL 時，重複控制列和過寬側欄擠掉結果。運維和治理頁面的技術碼與不同行為口徑容易讓使用者誤判影響。

## What Changes

改善全平台導航、設計元件、編輯器可調佈局、操作恢復、圖表下鑽、血緣決策及授權檢視。八輪逐步驗證，在隔離環境以相同工作資料比較。

## Capabilities

### New Capabilities

- `engineering-workspace` 管理工程工作區的跨頁上下文、編輯和排障行為。

### Modified Capabilities

無已歸檔規格需改寫。

## Impact

修改 platform-ui 及測試。保留既有資料語義、四語、Session、環境鑑權與服務端限制。
