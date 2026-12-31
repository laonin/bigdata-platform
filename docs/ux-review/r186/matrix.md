# R186 純空白維度的輸入驗證

基線 `685e963c9e53e27e586b55e4a148c2a8c27b072f`。本機合成、離線依賴、兩個 CPU、單一測試 JVM。沒有連線至現場服務或修改歷史資料。

## 輸入與既有鍵

沿用 CompositeKeyEncoder 既有 String.trim() 的 U+0000 至 U+0020 首尾處理。新模板、獨立核對 SQL 與查詢的分欄輸入會排除 NULL、處理後空值及全由 Unicode White_Space 組成的維度。具體為 U+0009–000D、0020、0085、00A0、1680、2000–200A、2028、2029、202F、205F、3000。U+200B 和 U+FEFF 不在此集合。本輪限定空白判斷，不推斷字形是否可見。

非空鍵的大小寫、內部空格、非 ASCII 空白前後綴均保留。既有分區編碼不變。向查詢請求明確提供完整 compositeKey 時依舊可尋址舊鍵。按欄位查值或設定核對樣本時，純空白回 MISSING_DIMENSION_VALUE。幣別僅用於換匯且不屬分組維度時，純空白採既有缺率計零，不允許空白鍵匹配匯率。人工改寫的腳本不在模板保證內。

## 測試結果

| 檢查 | 基線 | R186 |
|---|---|---|
| 出金原幣 SUM，幣別只有 U+2003 | 三路都產生 9 | 三路都不產生該鍵 |
| 25 種空白分別作 user_id、channel、currency，另含混合空白與 NULL | 會留下部分空白鍵 | 串流、Python 回補預覽、核對 SQL 均排除 |
| BTC、U+00A0 接 BTC、B 空格 TC | 5、4、8 | 三路保留 5、4、8，另驗 U+3000 開頭渠道及換行前內部空格 |
| 按欄位查值、明確指定完整鍵 | 兩者皆查詢 | 分欄拒絕空白且零儲存端呼叫，明確舊鍵及帶前綴的有效鍵照常查詢 |
| 不按幣別分組，U+2003 匯率表有兩筆衝突值 | 嘗試查找空白鍵 | 串流無查找，SQL 忽略無效匯率，兩方皆計零 |

4 個目標用例先重現 3 個失敗及 1 個空白查找觸發的測試錯誤，修後全部通過。指定回歸 143 項，含 FxParityTest 20、FxQualifierTest 7、TradeIntentCheckTest 67、UsdWithdrawalRuleTest 49。失敗、錯誤與略過皆為 0。JDK 17、Python 3.10、Maven 離線快取，從根目錄重跑如下。

```text
mvn -o -pl platform-feature-center -am "-Dtest=FxParityTest,FxQualifierTest,TradeIntentCheckTest,UsdWithdrawalRuleTest" -Dsurefire.failIfNoSpecifiedTests=false -DforkCount=1 test
```

## R184 同輸入 59 例

[合成回放關鍵輸出](replay.json)包含原輸入雜湊。原始 R184 AmountProbe.java 與 amount.py 在本輪臨時目錄重跑。兩次輸入完全相同，只有 currency_space 的三路結果發生變更。

- 基線原始參考計算 53 OK、2 ANCHORS、2 BLOCK_OK、2 DIFF，結束碼 1。
- 修改後原始參考計算 54 OK、2 ANCHORS、2 BLOCK_OK、1 DIFF，結束碼仍為 1。currency_space 的明確空值斷言已過。剩餘 native_trim 因原參考計算再用 Python strip() 將 U+00A0 接 BTC 併入 BTC，預期值為 9。沿用舊鍵契約時不得合併。
- 獨立複核同一份實際輸出，僅替換參考計算的空白處理如下，逐例對照所有串流、核對、回補結果，差異 0。保留兩個時間錨點個案和兩個匯率衝突正常攔截，未略過 native_trim。

```python
def trim(x):
    text = (x or '').strip(''.join(map(chr, range(33))))
    return '' if text.isspace() else text
```

## 邊界

GroovySandboxEngine、記憶體狀態、H2 2.2.224、生成的 Python 與模擬儲存查詢均在本機執行。未實測 Flink 叢集、Doris 正則式方言及效能、HBase 或舊自訂程式。歷史資料、分區與已產腳本原樣保留。核對使用新條件，舊空白鍵可能產生差異，重編或重建基線前需先核對；本輪未觸發重算或部署。
