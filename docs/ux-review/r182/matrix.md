# R182 分組鍵一致性

承接 R181 `2ac668c`。R177 同一套合成輸入的 59 例輸出和輸入檔 SHA-256 見 [outcomes.json](outcomes.json)。19 組腳本由實際編譯器生成。GroovySandboxEngine、CompositeKeyEncoder、記憶體狀態和測試查找表走串流路徑。獨立核對 SQL 和 Python 試算所用 SQL 在 H2 記憶庫執行。沒有連接外部叢集。

## 修正與觀察

依現行 CompositeKeyEncoder 的 String.trim() 處理每個維度，首尾 U+0000 至 U+0020 去除，NULL 與處理後空值不進組。保留內部空格、大小寫和其他 Unicode 字元。這也表示 U+2003、U+3000 等看似空白的字元仍是可識別的鍵。如業務要剔除這類代碼，需另訂資料清理規格並處理已存在的鍵。沒有更改分區與鍵編碼。

| 合成案例 | R181 結果 | R182 三路實測 |
| --- | --- | --- |
| key_pad | 即時同用戶 11，兩個 SQL 拆為 9、2 | 同一用戶 11 |
| key_blank | 即時無鍵，兩個 SQL 各多 9 | 無鍵 |
| native_key_pad | BTC 即時 11，兩個 SQL 拆為 9、2 | 同一用戶 BTC 11 |
| channel_pad | APP 即時 2，兩個 SQL 拆為 1、1 | 同一用戶 APP 2 |
| currency_space | U+2003 即時丟失，兩個 SQL 均 9 | 原幣鍵保留，9 |

- 回補與核對共用 SQL 投影，群組、回傳維度、複合鍵與空值條件皆採用同一正規化值。時間、金額及方向篩選保留原欄。欄位兼作維度時另取別名，方向分組不會將帶空格且原不符合方向條件的事件計入。
- Groovy 不再用會將 Unicode 空白換掉的 getStringOrDefault 做維度判斷。按欄位查值與核對樣本用同一套鍵規則。直接提供已編碼 compositeKey 的入口保留按原鍵查詢，以免歷史鍵被重新解釋。
- R177 合成重跑同 R181 方法，採同一參考計算與輸入，調整預期差異集合。差異由 9 → 5 → 0。55 例 OK。idle 與 per_currency 共 2 例按各鍵最新合格事件和全域回補時刻分開核算，結果符合各自的預期。匯率衝突與混合空值 2 例仍由 SQL 阻擋。
- 新增的 4 項 JUnit 在修正前為 3 個斷言失敗和 1 個鍵驗證錯誤。修正後以下 122 項全過，無略過。含 18 項 FxParityTest、7 項 FxQualifierTest、48 項 TradeIntentCheckTest、49 項 UsdWithdrawalRuleTest。使用 JDK 17、Python 3.10、Maven 離線快取、兩個 CPU 和單一測試 JVM。

```text
mvn -o -pl platform-feature-center -am "-Dtest=FxParityTest,FxQualifierTest,TradeIntentCheckTest,UsdWithdrawalRuleTest" -Dsurefire.failIfNoSpecifiedTests=false -DforkCount=1 test
```

## 升版邊界

新產生的模板採此規則。既有腳本和結果未改動，管理者觸發重新編譯時需核對舊鍵合併、消失或重建的影響。獨立核對 SQL 由服務依摘要產生，升版後可顯示舊基線已存在的分歧。重算前應檢查並保留舊版結果。本輪沒有回補、發布或資料遷移。尚未驗實體 Flink 狀態、Doris 型別與排序規則、正則式效能、HBase 寫入與舊自訂腳本。
