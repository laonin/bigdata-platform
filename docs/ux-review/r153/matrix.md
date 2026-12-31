# R153 · #56 Kafka 群組積壓

基線 0686ff9。依 [Data Explorer](../../../openspec/changes/add-data-explorer/specs/data-explorer/spec.md) 的 Lag 查詢及唯讀約束。值班人員要判斷消費是否已追平，尤其是剛擴分區、尚未提交 checkpoint 的活躍成員。

## 重現及口徑

E 組獨立合成 KRaft 4.4.0 紀錄 kafka.log 第 179–187 行，單一成員擴至兩區、P1 末端 1、提交集合空，三處皆列 0。手動提交 P0=0/P1=1 才確定追平。此輪重放此觀測至 Kafka Admin 替身，未另起真實 Kafka。原版新測試 7 案 6 失敗，含三處空集合誤判 0、部分提交誤列總數 1，以及缺末端時用已提交值代替。

| 情境 | 修後確認 |
| --- | --- |
| 活躍成員，P0/P1 皆未提交 | 清單、群組、主題的 totalLag 明確為 JSON null。已提交主題數 0，分區保留末端 0/1、未提交及未知 |
| P1 提交 0，P0 未提交 | P1 仍可見積壓 1。三處總數未知，已提交主題數 1 |
| P0=0、P1=1 或 P1=0 | 三處分別為數字 0 或 1 |
| 未提交的分區在另一主題 | 群組總數未知，完整主題仍報 0 |
| 無成員，僅歷史提交 | 只計可觀測的提交，跨兩主題 1+2=3。不推斷未分配且無提交的分區。兩者皆無時未知 |
| 末端遺漏、負值、提交超前、加總溢位 | 總數未知。不同時間的觀測不能保證原子快照，末端不以提交值補齊 |
| 瀏覽副作用 | 三入口只調用列舉、描述、讀取位移的 Admin 方法，租約均關閉。未取得 producer 或 consumer，Edge API 全部限定 GET |

API 的 totalLag、分區 lag、endOffset 可為 null，更新時前後端需配套。統計範圍是已分配與已提交分區的聯集，無法得知只存在於未分配訂閱中的分區。只處理消費組積壓，未改主題訊息量計算。

## 實測與重跑

- Java 17、離線 Maven、2 核、1 測試 JVM。執行 `mvn -o -pl platform-data-explorer -am -Dtest=KafkaGroupLagTest,KafkaBrowsePageTest,KafkaMessageDecoderTest -Dsurefire.failIfNoSpecifiedTests=false test`。補上溢位與不一致觀測後 8 案，合計 25 通過、0 略過。
- 在 platform-ui 以快取執行 `npm ci --offline --ignore-scripts --no-fund --no-audit`、`npm run build` 成功，Vite 既有大檔提醒。設定 BDP_PW 指向本機 Playwright。執行 `node tests/kafka-lag-r153.browser.mjs after`。基線用原版 UI 的 Vite 產物置於 target/r153/before 並帶 --before。瀏覽器資料另按修正前後 API 組裝，未串接真實後端。
- Edge 159.0.4402.78 合成回環站重啟後，375×812 觸控模擬、1366×850 鍵盤 Enter，繁中、簡中、英文、日文共 8 組。從 Kafka → events → 消費組，再切群組清單依次展開 fresh、partial、caught、inactive。兩站 49990、57455 已關閉。回歸 `node --test tests/kafka-range-r97.test.mjs` 3/3 及 `node tests/kafka-r97.browser.mjs after --ephemeral` 兩尺寸各 12 次讀取，64202 已退出。

| 尺寸 | 群組詳情 | 部分提交 | 主題群組 |
| --- | --- | --- | --- |
| 375 | [前](before-375-fresh.png) · [後](after-375-fresh.png) | [分區](after-375-partial.png) | [前](before-375-topic.png) · [後](after-375-topic.png) |
| 1366 | [前](before-1366-fresh.png) · [後](after-1366-fresh.png) | [分區](after-1366-partial.png) | [前](before-1366-topic.png) · [後](after-1366-topic.png) |
