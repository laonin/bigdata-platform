# 工程工作區設計

## Context

基準 c3674b563e63fe3bb9defeb52f427a5646b0c5d7。沿用 React、CodeMirror、React Flow、Dagre、Tailwind 與既有 API。舊驗收目錄保持原樣。

## Goals / Non-Goals

提高編輯與排障效率，以視窗量測、業務結果、鍵盤路徑、截圖和回歸為依據。保留既有環境鑑權，不加入展示帳戶或假資料分支。

## Decisions

- [VS Code](https://code.visualstudio.com/docs/configure/custom-layout) 的主次側欄適合樹與屬性並看。採可收合與記憶，避免複雜停駐排列增加學習成本。
- [Databricks SQL](https://docs.databricks.com/aws/en/sql/user/sql-editor/results) 的結果面板可就地核對查詢。保留嘗試與執行日誌，Worker 不返回的查詢列不予杜撰。
- [Airflow](https://airflow.apache.org/docs/apache-airflow/stable/ui.html) 的狀態下鑽、圖與資產上下游適合交接。明示已載入範圍，不以工作定義數作執行成功率分母。
- [Ant Design](https://ant.design/components/table/) 的表格模式適合大型矩陣。以原生表格固定標頭和首欄，避免再引進一套 UI 依賴。
- 偏好只保存版面。草稿限制於記憶體，依身份和環境卸載。錯誤操作可回復，保留原有敏感變更二次確認。以六尺寸、四語、日夜、權限狀態和合成資料交叉驗證。

## Risks / Trade-offs

瀏覽器字型與背景負載會影響量測，記錄測試條件。高密度採局部捲動，窄螢幕減少同時出現的動作。大圖預設可聚焦子圖。視覺評分只作審查清單。
