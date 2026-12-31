# R181 交易方向一致性

基線 `99163fe`。只在獨立工作樹使用合成事件、本機 GroovySandboxEngine、記憶體 H2 與 Python。沒有連接叢集或模型。

## 重現及修正

`StructuredIntentValidator` 對方向過濾要求核准的 `biz_type`。確認單、回補 SQL 與核對 SQL 都使用該欄。原模板在 Groovy 呼叫 `getStringOrDefault` 時，還會讀取 `tx_type`，並在正式欄缺失、NULL 或空白時替代。新模板只讀 `biz_type`，同樣忽略方向值的大小寫，保留原先兩側有空格不匹配的行為。沒有增加別名推斷或變更人工模板的欄位授權範圍。

| R177 合成案例 | 基線串流 | 新串流 | Python 產生 SQL / 核對 SQL |
| --- | ---: | ---: | ---: |
| biz_fx_null，缺方向 3 BTC × 20 及有效 2 USD | 60 | 2 | 2 / 2 |
| biz_absent、biz_blank | 9 | 2 | 2 / 2 |
| biz_deposit | 6 | 1 | 1 / 1 |
| biz_fx_clean、biz_deposit_clean | 60、6 | 60、6 | 各與串流相等 |

## 回歸

- 將 R177 合成 AmountProbe 與 amount.py 複製到本輪忽略目錄，以相同輸入、獨立計算和 19 組編譯對照，僅調整修正後應有結果的斷言。59 例由 46 OK、2 時間錨點、2 正常阻擋、9 差異轉為 50 OK、2 時間錨點、2 正常阻擋、5 差異。剩餘 key_pad、key_blank、native_key_pad、channel_pad、currency_space 交 R182。
- 新增入金與出金、缺欄、NULL、空白、相反方向、大小寫與正常映射三路對照。合成多筆混合用例修正前 A=100、應為 2，修正後一致。AI 核准欄位反例僅保留 tx_type 仍拒絕。
- 可從專案根目錄用 JDK 17、Python 3.10、Maven 離線快取重跑。兩個 CPU、單測試 JVM。118 項通過，失敗、錯誤、略過均為 0。

```text
mvn -o -pl platform-feature-center -am "-Dtest=FxParityTest,FxQualifierTest,TradeIntentCheckTest,UsdWithdrawalRuleTest" -Dsurefire.failIfNoSpecifiedTests=false -DforkCount=1 test
```

## 邊界

無資料遷移，既有腳本、快照和已累計值原樣保留。舊稿及已發布模板如含替代欄，須由管理者檢查來源是否正確供應 biz_type，再依一般流程重新產稿、複核並決定是否切版和重建基線。顯式重回補可重新編譯平台模板，升版前需評估昔日替代事件對結果的影響。未碰自訂腳本，未驗實體 Flink、Doris 或 HBase。
