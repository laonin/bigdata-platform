# R49 合成 Kafka Explorer 與 Flink 驗收

本頁保留 R49 基準。三項差異已在 [R51 修復與重跑](R51.md) 中核對，現行腳本會斷言修復後的行為。原始失敗證據未改動。

## 執行方式

WSL Ubuntu-24.04 的 qilin 帳戶，在工作樹根目錄執行。第二行包含 Explorer，兩行均使用新的暫存路徑和實例。

```bash
env -i PATH=/usr/bin:/bin USER=qilin LANG=C.UTF-8 bash docs/ux-review/lab-kafka49/run.sh
env -i PATH=/usr/bin:/bin USER=qilin LANG=C.UTF-8 bash docs/ux-review/lab-kafka49/run.sh flink
```

使用本機 Kafka 4.4.0 的 libs、Flink 2.3.1 的 lib 和 D:/service/maven/repo。沒有載入安裝目錄的配置。腳本以一般使用者建立 user、net、PID、mount namespace，啟用 lo 後移除 capabilities。每次新建 KRaft、合成 cluster ID、topic、group 及單日 CA，所有金鑰與合成身分材料在私有 tmpfs。TLS 驗證 127.0.0.1。CPU 13、nice 12，服務階段每約 300 ms 加總 RSS，超過 2650000 KiB 即停止，此為取樣保護。未啟動 Maven，javac 只輸出到暫存路徑。

## R49 產品覆蓋

[原始失敗證據與輸出](explorer-evidence.md) 來自正式 KafkaExplorerService、ExplorerClientCache、KafkaClientPropertiesFactory、KafkaMessageDecoder 和 DTO，直接呼叫 Java 服務。只為環境登錄、維護閘門、未用到的 HBase 類型提供本地替身。未驗收正式環境目錄、RBAC、REST 或 UI。首次嘗試的獨立 classpath 缺 zstd，補齊 Kafka Client 3.8.0 的三項本機壓縮依賴後，基礎斷言 37 項通過。

三分區資料量為 6、4、0。消費組已提交 2、1，lag 分別 4、3，空分區沒有已提交位置。瀏覽前後均為 7。中文 JSON、中文鍵、空字串、null tombstone、二進位、空主題、空分區、時間戳定位、header 鍵值及無命中均有讀回核對。頁面是無狀態的 offset／limit 查詢，沒有跨分區游標。

1. 以建立時間交錯的兩個分區用 EARLIEST 取兩筆，三次均先取完一個分區的兩筆，遺漏另一分區更早的資料。
2. 分區 0 從 offset 3 取 3 筆剛好到底，仍回 truncated=true。從 offset 6 讀取為空。
3. 同一訊息的兩個 region header 依序為華東、華北。Map 最後只保留華北，搜尋華東無命中。此為 R49 的 DTO 和顯示契約缺口。

R49 產品檔案 SHA-256

```text
037ce48f296ac380b84ceb1740dcae5fa0880c68a7659ddf20037db416d12aff KafkaExplorerService.java
8acf28b102884f2d35b0dc92dcd51779d67569c8cb3c2f286df3d0f62f791522 KafkaMessageDecoder.java
8a022c7e82cdcbdf098068c9702b5bc489950fc4a7aca5f30906f65b812d1b63 ExplorerClientCache.java
4f53a446fc04071a6e52035c5c991728f8dd1472d901731ee1ea73212bee1b72 WorkloadKafkaSource.java
```

## Flink MiniCluster

2026-12-30 07:27:47–07:29:13 UTC。第二個成功實例 `2jJPfS9eXwFl_vRFNorvag` 的 Explorer 斷言亦通過，跨分區小頁這次三次均為 [0@0, 0@1]，仍與完整排序的前兩筆不同。接著在同一個私有 broker 新建獨立主題，使用 Flink 2.3.1 本地 MiniCluster、Kafka Connector 5.1.0-2.3 和正式 WorkloadKafkaSource、PositionReader、BdpKafkaRecordDeserializationSchema、flat-json parser、ControlPlaneWorkloadClient。HTTPS 端點以當輪合成資料提供 bootstrap-spec。helpers.py 只擷取 BdpDynamicFeatureJob 和 CutoverPlan 此路徑引用的靜態方法原文，避免編譯其他作業和外部 Sink。

設定 earliest，啟動末端位置為 2、1、0。首段的 tombstone 無業務輸出，三個位置標記攜帶的是下一個 offset 減一。收到兩筆業務事件和三個標記後，再向各分區寫一筆。以 executeAndCollect 收到三筆即關閉，核對每一個欄位和集合，無外部 Sink。未測故障重啟、checkpoint 或完整作業部署。

```text
input 0@0 臺中
input 0@1 null
input 1@0 上海
MiniCluster output 2@-1=position
MiniCluster output 1@0=49/orders/上海
MiniCluster output 0@0=49/orders/臺中
MiniCluster output 0@1=position
MiniCluster output 1@0=position
input 0@2 成都
input 1@1 深圳
input 2@0 桃園
MiniCluster output 0@2=49/orders/成都
MiniCluster output 1@1=49/orders/深圳
MiniCluster output 2@0=49/orders/桃園
WorkloadKafkaSource replay + live OK topic=qa49-flink-79382c17 HTTPS bootstrap=2
Kafka stopped, no listeners, sources unchanged, sampled peak KiB=642792
Wed Dec 30 07:29:13 UTC 2026
temporary root removed
```
