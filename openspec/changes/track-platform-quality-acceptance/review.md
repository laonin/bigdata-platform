# 數據平台獨立驗收紀錄

[追蹤任務](tasks.md) · [原工作區進度](../unify-data-development-workspace/progress.md) · [原調度 9.4](../offline-task-scheduler-and-fine-grained-rbac/tasks.md)

實測區分獨立 Chrome 操作、開發端可重現驗收及真實部署檢查。隔離任務編號只對本次測試資料有效。第 14 輪團隊自評為 91，分數不代表生產叢集的整合結果。

## 第 15 輪　衝突保稿

以 #85 來源建立獨立任務 #7。舊版先後儲存 141 和 142，第二頁的重試只能清除錯誤，再次儲存仍遭拒絕。載入新版後，以兩個分頁開啟同一筆 141。第一頁改成 151，第二頁改成 152。第一頁儲存後，第二頁可在唯讀比較裡同時看到兩份 SQL。按「保留本頁」後 152 仍在，再開比較並另存，副本可改名並取得獨立編碼。重新載入目錄後分別開啟，#7 保留 151，#13「副本 1」保留 152，兩者均為 #85 草稿，沒有派發。

七個模組的實操包含來源分類、新建計算作業再取消、特徵模板、Doris SQL、角色矩陣、調度節點及概覽。18080 程序 96200 → 128108，獨立檢查 /ops 200、健康 UP、36 份前端資產一致。開發端 50 項前端及 60 項後端通過，另核對授權和兩個心跳。[操作矩陣](../../../docs/ux-review/r15/matrix.md)

## 產品設計對照與取捨

以下是文件和官方介面圖對照。這些平台沒有連入本機驗收站。由本機 agy 指定 Gemini Carbon High，就現有版面和操作流程的文字描述取得兩份設計意見。此處列的是本平台採用的設計判準。

| 使用情境 | 參考依據 | 本平台決策 | 驗收方法 |
|---|---|---|---|
| 從資料開始 | DataWorks 在開發環境建立集成任務，按任務類型決定如何調度。[集成任務](https://help.aliyun.com/zh/dataworks/user-guide/data-integration-new-data-studio/) | 由來源啟動授權 SQL 開發，保留現有任務、來源篩選和執行條件。特徵計算需明示規則要求。 | 點 #85 和 #89 核對目標庫，回來源檢查篩選。#5 和 #90 不提供開稿。 |
| 編寫 SQL | DataWorks 新版把運行保留在上方，運行參數由側邊設定。[新版功能與畫面](https://help.aliyun.com/zh/dataworks/user-guide/key-feature-changes-after-upgrading-from-datastudio-to-data-studio) Databricks 把運算資源、查詢和物件瀏覽放入同一工作區。[編輯器](https://docs.databricks.com/aws/en/sql/user/sql-editor/) · [查詢與目錄](https://docs.databricks.com/aws/en/sql/user/sql-editor/write-queries) | 讓環境、庫與執行資格靠近主操作。將低頻設定移入可展開區，保留一鍵回到錯誤欄位的途徑。 | 1366 寬用相同任務比較可見編輯寬高，跨頁往返覆核 SQL、焦點和游標。 |
| 查看單次結果 | AWS Glue Studio 分開呈現腳本、作業設定、執行和可調預覽。[作業編輯器](https://docs.aws.amazon.com/glue/latest/dg/job-editor-features.html) | 無資料時收起空白面板，有輸出時提供同任務的結果或日誌。 | 從特定任務選一次執行，再切任務，不能殘留上一任務的狀態和結果。 |
| 值班排查 | AWS Glue 可由彙總進入對應執行清單。Databricks 的執行圖、錯誤和清單共用篩選。[Glue 執行監看](https://docs.aws.amazon.com/glue/latest/dg/view-job-runs.html) · [Lakeflow Jobs 監看](https://docs.databricks.com/aws/en/jobs/monitor) | 讓全域巡檢與單一任務除錯有不同入口。異常按影響優先排序，未取得的指標呈現未知。 | 從異常定位到正確實例或詳情，再返回原工作區。未接入的能力不提供假按鈕。 |
| 清單與空狀態 | Cloudscape 區分沒有資產和搜尋無匹配。[空狀態指引](https://cloudscape.design/patterns/general/empty-states/) | 有資產但沒有符合條件時，直接提供清除篩選。減少彩色狀態塊，突出開發，讓刪除遠離日常主操作。 | 輸入無匹配字串後清除，還原所有可見資產及鍵盤焦點。 |

Carbon High 建議優先增加編輯寬度、將結果收成可按需展開的底欄、把跨作業監控移到獨立視圖，並用中性色和有文字的狀態降低視覺干擾。1366 寬的 880 像素編輯區是參考目標，需和小螢幕及面板展開狀況一併判讀。保留手機編輯和既有授權限制，未採用持久化未存 SQL 的建議。

## 復原、過期和撤權的交叉驗收

第 15 輪開發端重啟測試服務，在其他頁面已更新的情況下復原舊稿，按儲存先比較，未發出覆寫請求。第 16 輪另以隔離合成使用者操作，在儲存前、開啟衝突比較後撤權，取得 403，舊稿及比較內容不再可見。這裡採用開發端的角色試驗與矩陣，搭配上述獨立雙分頁複驗，不涉及業務帳戶。[復原比較](../../../docs/ux-review/r15/r15-compare.png) · [撤權驗收](../../../docs/ux-review/r16/matrix.md)
