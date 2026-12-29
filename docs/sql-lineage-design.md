# 表級血緣與任務依賴

## 使用方式

在開發工作台指定環境、來源及預設資料庫後執行血緣分析。以下腳本產出 `mart.daily`，來源是 `raw.orders` 及 `ref.currency`。區域名稱 `orders` 不會成為額外的來源。

```sql
WITH orders AS (
    SELECT currency, amount
    FROM raw.orders
    WHERE dt = '${bizdate}'
)
INSERT INTO mart.daily
SELECT c.code, SUM(o.amount)
FROM orders o
JOIN ref.currency c ON c.code = o.currency
GROUP BY c.code;
```

Python 與 Shell 僅接受明確的註解提示，不執行、不推測動態程式。SQL 可使用獨立的 `-- @input raw.orders` 或 `/* @output mart.daily */`。單行可使用複數名稱、冒號與逗號分隔的庫表清單。提示不能指定其他環境或叢集，也不會移除語法樹已找到的表。

```python
# @inputs: raw.orders, ref.currency
# @output mart.daily
```

## 實體座標

控制面依已驗證的環境與資料源決定 `env` 與 `cluster`。同一實體叢集若出現多個邏輯來源，傳入相同的權威叢集識別才能匹配。名稱只在 SQL 輸入邊界去除外層反引號、雙引號並還原雙寫。實體庫表保留大小寫、空白及 Unicode 碼位，CTE 別名以 Locale.ROOT 不分大小寫。未限定表名使用資料源預設庫，USE 僅影響其後語句。未知、空白或含控制字元的座標不可用作萬用匹配。未映射的多層 catalog 及動態表名只回報警告，須先解析實體座標或補充提示。

`TableId.fqn()` 依環境、叢集、庫、表的順序，對各欄輸出「UTF-8 位元組長度的十進位表示、冒號、原內容」，再串接四段。例 `3:dev4:east3:庫5:sales` 對應的 SHA-256 小寫十六進位值為 `38d3a65a666a249c6a17c1445bef41071a34ada06c2c893f8e79ca1aee17e25c`。生產者查詢先使用 `fqn_hash` 與方向索引，再比對完整座標及環境，避免分隔符歧義、碰撞或跨環境誤連。雜湊不提供授權能力。

## 解析及可信度

1. `SqlTokens` 依引號及註解切句。去除普通註解、遮蔽單引號常量，將模板轉為可建樹的佔位識別符，正規化 INSERT OVERWRITE、分區及 WITH LABEL。這份分析文本不能送往執行器。上限為 262144 個 Java 字元單元、256 個語句、64 層括號。
2. `SqlLineage` 以 JSQLParser 4.9 建樹，追蹤 SELECT、JOIN、UNION、巢狀查詢、INSERT、CTAS、MERGE 及 USE。寫入目標按節點身分識別。非遞迴 CTE 先解析本體再註冊別名，離開子查詢即銷毀區域名稱。
3. 同句先讀後寫，保留同名歷史讀取，交由開發者選定負週期偏移。前句已寫而後句再次讀取的表記入 `internal`，該讀取不再是外部依賴。持久產出保留至明確 DROP，暫存表不對外輸出。
4. 建樹失敗時，從已隔離常量的詞元找可定位的 FROM、JOIN、USING 及寫入目標。這是候選提示，無法保證複雜方言、動態 SQL 或不完整語法的完整性。不得依其結果進行 SQL 安全判斷或清除原有閘門。

| confidence | 判定 | 建議 |
| --- | --- | --- |
| AST | 所有語句成功建樹且無提示或警告 | 允許匹配唯一可信上游 |
| HINT | 包含人工提示且無警告 | 核對來源及產出後確認 |
| LEXER_FALLBACK | 有可定位表及警告 | 保留舊依賴，檢查方言或缺失座標 |
| UNKNOWN | 有警告且無可定位表 | 補齊資訊，不能視為無依賴 |

## 決策合併與運維

`Dag.resolve` 以「上游任務、相對週期」為決策鍵，先保留人工鎖定 MANUAL_PINNED、排除 MANUAL_EXCLUDED 與歷史邊，再加入候選。可信且唯一的上游為 AUTO_CONFIRMED。多個候選或低可信度為 AUTO_SUGGESTED，需人工處理。沒有生產者的來源列入 unresolved，交由外部就緒策略確認。非 AST 結果保留既有自動邊，避免因解析降級而意外解除阻塞。決策異動回傳 added、removed，狀態更改呈現為撤銷舊決策並新增新決策。

`Dag.sameCycle` 只納入有效當期邊。偏移為負的依賴須以實際業務週期查詢歷史成功實例。保存及發佈端須先鎖定環境、重讀圖、覆蓋本次變更，再執行 `Dag.cycle`。迭代 DFS 遇到當前路徑中的節點才回報閉環，例 `[2,3,4,2]`，不包含進入環前的節點。上層應補上名稱並回傳 DAG_CYCLE_DETECTED，整筆回滾。`Dag.downstream` 建立反向索引後以廣度優先求包含起點的下游閉包，在入列時去重。兩種遍歷均為 O(V+E)，結果只表示影響範圍，實際啟動仍須等候上游。

## 驗證

在專案根目錄設定 `MAVEN_REPO` 指向既有 Maven 本機倉庫，於 PowerShell 執行下列隔離測試。無須接觸來源集群。

```powershell
mvn "-Dmaven.repo.local=$env:MAVEN_REPO" -pl platform-offline-scheduler -am test '-Dtest=SqlLineageTest,TableIdTest,DagTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

測試涵蓋完整輸入與輸出集合、案例可信度、過長與敏感資訊處理、序列化向量、環境隔離、人工覆寫，以及五萬節點的長鏈和環。此測試集只驗證純運算，交易互斥及併發發佈須由儲存層的整合測試另行驗證。
