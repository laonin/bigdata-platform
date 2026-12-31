# QA220 #52 ｜離線 Worker 計數證據

基線 `b60d9a3`。範圍為 Python Worker 的可選回覆、暫存 SQLite 相容與合成測試。未操作真 Worker、業務資料庫、排程、告警或下游任務。控制面及 UI 另行交付。

## 回覆契約

僅成功的 SQL 子程序可透過專用管線提供 `stats`。新欄與舊的頂層 `affectedRows` 並存，不從舊計數推算查詢結果。長整數範圍為 0 至 9223372036854775807。只保存統計，結果列、欄名、SQL 及統計控制行不進入工作日誌。原有 `statement N affected X` 累計完成事件留給部分執行的重播保護。

| 路徑 | 舊版差異 | 新版回覆或測試結果 |
|---|---|---|
| 單句查詢空集、兩列 | 都只有頂層 0 | `{"version":1,"resultSet":"PRESENT","returnedRows":0}` 與 2，頂層均為 0 |
| 串流批次邊界 | 丟棄查詢筆數 | 512、1025 筆分批計數，未使用驅動的未知哨兵，未發第二次查詢 |
| 單句直接 INSERT、UPDATE、DELETE | 缺數與零可能相同 | 明確 OK 回覆及合法數值才有 `{"version":1,"resultSet":"NONE","affectedRows":0}` 等數值。這是受影響筆數，不能區分未匹配與未改值 |
| DDL 或不可靠 DML 計數 | 可為 0 | `NONE` 不帶數字。負數、布林、浮點、缺值、溢位都不判零。前置註解或 CTE 等非直接 DML 也不推算 |
| 多語句、Hive、多結果或未證實 EOF | 可為 0 | `{"version":1,"resultSet":"UNKNOWN"}`。既有兩次各 2 筆的寫入仍記累計 2、4 |
| 讀取中斷、提交失敗、後句錯誤 | 必須保留完成事件 | 無統計。首句完成 0 後失敗仍有原事件與 SQL_EXECUTION_FAILED |
| 舊紀錄、錯誤版本或異常管線 | 沒有統計 | 舊資料不回填。重複、超界、負數、UNKNOWN 攜數字不採信 |
| 去重與保留期限 | 已有派發指紋 | 相同派發碼重查不重送，日誌過期仍回報 2，SQLite 內找不到合成列的 private 字樣 |

數據來源為合成游標，另以 PyMySQL 1.2.0 的實際 SSCursor 與 MySQLResult 解析合成 EOF/OK 封包，均涵蓋 0 和 2。未開資料庫連線。判斷依賴 PyMySQL 內部的結果旗標 `has_next`，缺失時保守標記 UNKNOWN。未驗證專案固定的 1.1.1、實體引擎、多句逐句計數或 Hive 完整讀取。

## SQLite 升級與回退

初始化持有原 Worker 獨占鎖，舊 `attempt` 表只增加可空的 `stats TEXT`，與終態一起更新。回退前先正常結束該 Worker，再以舊版開啟同一目錄，不刪欄位或重建派發紀錄。舊版用具名欄位存取，新端讀不到統計時不得把舊 0 當已核驗。

自動測試覆蓋舊表、舊 SQL、新增與重開。另在一次性臨時目錄載入 `git show b60d9a3` 的原版 Dispatcher 與 Executor，實測舊版建表 → 新版查詢保存 2 → 舊版讀 SUCCESS 和頂層 0 並新增另一派發 → 新版重開。原統計仍是 2，回退期間的新增紀錄無統計。確認臨時目錄已移除。

## 重跑

在 `offline-backfill-runner` 以 Windows Python 3.12 執行，原測試未改。

```powershell
py -3.12 -B -m unittest -v test_offline_stats test_offline_dispatch test_offline_executor test_offline_process
py -3.12 -B -m unittest -v test_offline_sql
```

新測試在原版得到 24 個子案例失敗及 1 個缺 stats 錯誤，改後 9 項全過。第一條命令共 28 項，27 通過，Windows 無 POSIX shell 跳過 1 項，含自建短命回環 mTLS 測試，已關閉。

第二條命令在原版及改後均為 12 個方法中 7 通過、4 個方法合計 12 個子案例依賴錯誤、1 個斷言失敗。本機離線環境缺 sqlparse 與 TCLIService，故無法驗證完整切句及 HS2 取消，驅動錯誤用例在載入階段已回 SQL_DRIVER_UNAVAILABLE。未安裝外部套件，未降低測試條件。完整 SQL 測試仍需備有 requirements-offline.txt 依賴的隔離環境。
