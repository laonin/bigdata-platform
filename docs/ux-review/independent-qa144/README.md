# R144　跨週期調度與補算的合併驗收

台北 2026-12-31。隔離基線為 R138 8b521aa 加 R139 7b8ffbc，在本地形成 1af4a73。此後只加測試及說明。未改動 R123，未驗收其他開發分支或現場部署。

## 先重現，再驗改版

先從 R137 a67c5d1 及 797b10a 取兩份原始測試。第一次執行 281 項時，有 7 項被新的發佈檢查提前拒絕，包含 R138 原有重試測試 3 項。保留[首次摘要及複驗](summary.txt)。原版的真實失敗、R138 修正後的[單獨驗收](../r138/matrix.md)與本次結果各自保留。

- 每小時 05 分與 10 分的零偏移現在必須在發佈時回覆 DEPENDENCY_SLOT_MISMATCH，不能生成第二個版本或任何實例。上游改每日時，已在等 10:00 的消費者仍需等待。其他 17 個時間、偏移、匯合和認領案例沿用 R137 的斷言。
- 補算保留兩種不相容設定，明確驗證拒絕及沒有嘗試。另設四個同時刻可相交的對照。生產者從每小時改為每日中午，較早的 CRON 成功不能替換 B1 的上一批。每日中午改回每小時，B1 的前一天已成功時不能再等待不存在的 11:00。
- R138 的三項重試用例先驗證把 10:15 改成零時被拒，已發佈的版本不變。再改成仍對齊的每日 10:15，繼續核對舊時刻、失敗重試及再次單跑。沒有停用產品檢查。

## 複驗結果

| 項目 | 結果 | 限制 |
| --- | --- | --- |
| 調度模組 | 283 / 283 | 含 H2、固定業務時間、合成狀態和單元測試 |
| MySQL 9.7.1 | 42 / 42 | 重跑 19 個一般依賴、6 個補算和 17 個版本用例，不與上列相加。獨佔臨時服務，使用 TLS，每例獨立結構。退出 0 並回收目錄 |
| 結構與遷移 | 4 / 4 | H2 執行 Flyway 至 V7。MySQL 僅執行測試用 V6 及 V7 結構，尚未驗證帶歷史資料的整條遷移 |
| 前端 | 213 / 213 | npm test 及建置，入口 index-DKmNCWkl.js |
| 瀏覽器 | 8 / 8 | 隔離靜態站啟動後在四語各操作 375 觸控模擬及 1366 鍵盤。取消沒有提交，發佈衝突僅一次，跳轉後儲存負偏移，不自動發佈，已關站。使用合成 API |

現有發佈檢查只看未來五個時間點，不保證往後每個節日及夏令時都相交。沒有實機、實體 Worker、完整資料庫升級、服務故障切換或此版長測結果。

## 重新執行

使用 Windows、JDK 17、Maven 離線快取和 Python 3.10 的 psutil。先確認沒有設定外部測試資料來源。MySQL 腳本只使用新的本地拋棄式資料目錄。前端需有本地 Playwright 與瀏覽器，BDP_PW 指向已安裝的 Playwright 套件。

    mvn.cmd -o -B -ntp -pl platform-offline-scheduler -am "-Dtest=com.bdp.offline.**.*Test" "-Dsurefire.failIfNoSpecifiedTests=false" test
    python.exe -I -B -X utf8 docs/ux-review/independent-qa144/mysql144.py
    mvn.cmd -o -B -ntp -pl platform-server -am "-Dtest=OfflineSchemaTest,V3SchemaFlywayValidateTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
    Set-Location platform-ui
    npm.cmd ci --offline --ignore-scripts --no-audit --no-fund
    npm.cmd test
    npm.cmd run build
    node.exe tests/dependency-r139.browser.mjs
