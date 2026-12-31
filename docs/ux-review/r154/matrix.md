# R154 · 驗收 #7 / #7B · 編輯衝突與離線引用

獨立基準 fda3df23626004e6d03b7f441f8c889f79911ead。延續 R152，只使用本機合成資料，無服務上線、無真實調度。對照 TaskStore.lock、TaskService.publish 及 environment-cluster-registry 的同環境資料源約束。

## 重現及回歸

|步驟|原結果|改後結果|
|---|---|---|
|RUNNING 作業引用 Kafka。兩份 v1，第一份改 topic_new 和 flat-json，第二份僅想改名卻帶回 topic_a 和 canal-json|MockMvc 期待 409 卻回 200，v3 變回舊 Topic|409 DATASOURCE_VERSION_CONFLICT，仍為 v2，名稱、Topic 及格式不變。使用新版明確改名成功|
|引用中的 Kafka 嘗試不帶版本改綁|原 QA 可改回|409 DATASOURCE_VERSION_REQUIRED。解除作業引用後舊客戶端仍可更新|
|V6 只有 ACTIVE v1 的快照引用同環境來源，工作稿已換為 Python、next_fire 為空|服務紅測預期拒刪卻未拋錯|409 DATASOURCE_OFFLINE_PUBLISHED。PAUSED 同樣保留，停用來源亦拒絕|
|僅草稿、舊版取消中實例、暫停補算尚有凍結版本|追加控制組|依序拒絕，區分 DRAFT 與 PENDING。找不到現行快照時拒絕並提示核對|
|現行版本改成不同引擎、另環境的草稿、參數內相似 ID、已結束實例與補算|追加控制組|可移除。同碼重建取得另一 ID，唯讀歷史快照仍保存原 ID，未改寫|

服務側使用環境寫鎖，重新讀取被編輯的資產，提交版本須與當前版本相同。UI 編輯提交皆帶 expectedVersion。不帶版號的舊 API 除已被作業引用且變更 Kafka Topic、叢集、事件格式或辨識欄的情況外仍保留原相容性，不保證其他舊 API 寫入能偵測過期。已知版本的明確改綁可生效，未更動執行中 Flink 的部署或更新策略。

V6 讀取頂層 datasourceId、type 及精確環境，按 ID 每頁 16 筆，不把 SQL、名稱、內嵌參數當作引用。針對現行平台的 DORIS 離線來源，刪除、明確停用或改動目標座標前核對。草稿需換源後儲存，現行發佈需重新發佈或移除任務，暫停保留引用，未完成工作需先處理。只有過期的歷史版本不阻擋，重跑該歷史仍須符合原 ID 和執行端限制。無 V6 表的獨立資料源環境不套用此檢查。沒有新遷移。

## 畫面與重跑

Edge 159.0.4402.78，1366×850 桌面與 375×812 觸控模擬，繁中、簡中、英文、日文共 8 組，每組操作一次衝突恢復及一次發佈引用拒刪。v3 原輸入保留，Enter 讀取 v4 的同 ID、環境及類型，對照時沒有第二次 PUT，明確取代後重改名稱並儲存才送 v4，保留新版欄位與邏輯表。刪除拒絕後不能再按確認，可取消，僅一次 DELETE。所有 API 回應攔截。基準 59203，修正後 51365，前兩次測試定位點選到編輯或不存在的圖示，已改用可存取按鈕名稱。

- [手機編輯前](before-375-copy.png) → [衝突核對](after-375-copy.png) · [拒刪](after-375-publication.png)
- [桌面編輯前](before-1366-copy.png) → [衝突核對](after-1366-copy.png) · [拒刪](after-1366-publication.png)

H2 的資料源測試套用原 V1–V4，引用案例加載正式 V6 建表腳本。兩個首跑各 1 例失敗，修正後 11+9 共 20/20 通過，無跳過。未跑實體 MySQL、Kafka、Doris 或 Flink，未做跨資料庫併發壓測，非真手機。未驗大批次計畫對鎖等待時間的影響。

```powershell
mvn -o -B -ntp -pl platform-datasource -am test "-Dtest=DorisReadCheckTest,DatasourceMultiEnvIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
Set-Location platform-ui
npm ci --offline --no-audit --no-fund --ignore-scripts
npm run build
node tests/datasource-version-r154.browser.mjs after
node tests/doris-read-r152.browser.mjs after
node tests/datasources-r93.browser.mjs after --ephemeral
```

需已快取依賴及設定 BDP_PW 指向本機 Playwright。站點用動態回環埠，測後關閉。
前端建置通過。R152 回歸 60228 四語兩尺寸 40 次探測通過，R93 回歸 60568 兩尺寸舊探測及重試通過。
