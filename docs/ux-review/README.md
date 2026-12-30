# 工程工作區檢視

基準 c3674b5。使用隔離 MySQL 元數據庫、獨立 TLS 任務來源、Java、Worker、Edge 與合成資料。業務驗收與壓力資料只在隔離埠使用。桌面使用 1366 × 768，手機使用 390 × 844。

## 頁面與處理順序

| 頁面 | 操作與觀察 | 等級及處置 |
|---|---|---|
| 系統概覽 | 進入空環境，健康比例及統計同時搶焦點 | P2 簡化卡片及強調層次 |
| 數據源 | 檢查新增入口、空清單及長標題 | P2 收斂重複樣式 |
| 計算作業 | 檢查新建入口及無作業狀態 | P2 統一空白與按鈕 |
| 離線開發 | 選取已發佈任務，結果日誌低於筆電可用區，手機底欄遮住業務時間 | P1 壓縮操作列並保留底部空間 |
| 運維 | 兩個節點被放大，任務數與成功實例數並列 | P1 區別口徑與圖形焦點 |
| 實時特徵 | 切換清單與對話的入口密集 | P2 梳理主要導航 |
| 數據瀏覽 | 空叢集時不能執行查詢，外部連線維持關閉 | P3 檢查未選取狀態 |
| 管理 | 權限矩陣橫向移動易失去欄位對照 | P1 固定欄名及資源，補商業意義 |
| 跨環境 | 舊身份或舊環境持有的緩衝不得重現 | P0 回歸門檻，未觀察到越權 |

P0 涉及資料或權限，P1 阻礙常用流程，P2 影響操作成本，P3 為細部一致性。評分、實測限制與前後截圖見[進度](../../openspec/changes/enterprise-data-platform-ux-redesign/progress.md)。

## 本機更新

原版 V4 服務使用原工作樹製品。初次遷移只在本機持久副本套用 V5 和 V6。確認 20 張原表、管理員與唯一預設環境，升級後比對 19 張非 Flyway 表。交接前後僅允許兩筆工作負載心跳時間變動，舊進程停止後再同步該時間並檢查完整欄位。原庫仍供獨立的舊服務使用，兩庫之後各自寫入，不會自動合併。

本機操作入口位於目前 Windows 使用者的應用資料目錄。請在本專案獨立工作樹建置並完成隔離驗收後，單一操作者執行下列命令，輪次改為當前值。

```powershell
$release = Join-Path $env:LOCALAPPDATA 'BDP/workspace-18080'
pwsh -NoProfile -File (Join-Path $release 'roll.ps1') -Round 2
```

流程驗證當前 PID、資料與未結作業，在回環臨時埠啟動相同後端與本輪靜態目錄，驗證 JS/CSS 位元組、健康狀態、CSRF 及匿名端點拒絕。成功才交接 18080，失敗時前一版恢復監聽。執行歷史在本機 history.txt。不要重作首次複製。若已有新資料，禁止直接切回原庫而忽略兩庫差異。重啟會使記憶體 Session 失效。自動派發、Shell、背景探測、啟動同步和共享掛載清理均關閉。既有 Flink 作業留在原處，停用共享掛載期間勿從本機發起需要該掛載的新作業。

## 第 10 至 14 輪

[變更紀錄與版本核對](../../openspec/changes/unify-data-development-workspace/progress.md)包括每輪 PID、JAR、JS、CSS 與限制。第 10 輪起，每次交接以同輪的 JAR 與靜態資產配對，並以授權來源 API 驗證隔離關係。日常使用見[工作區指南](../offline-scheduler-user-guide.md)。

|輪次|實際操作|前後對照|
|---|---|---|
|10|[來源開發與執行條件](r10/matrix.md)|[來源清單](r10/r10-source-before.png) → [選擇來源](r10/r10-source-85.png)|
|11|[目標命名與欄位修正](r11/matrix.md)|[儲存失敗](r11/r11-validation-before.png) → [欄位定位](r11/r11-validation-after.png)|
|12|[集成與搜尋](r12/matrix.md)|[來源預填](r12/r12-type-before.png) → [依類型顯示](r12/r12-type.png)|
|13|[實例健康、血緣與切庫](r13/matrix.md)|[原血緣](r13/r13-read-before.png) → [上游說明](r13/r13-read-after.png)|
|14|[跨裝置、容量與復原](r14/matrix.md)|[桌面](r14/r14-desk-before.png) → [新版](r14/r14-desk-after.png) · [手機](r14/r14-phone-before.png) → [新版](r14/r14-phone-after.png)|


## 第 15 至 28 輪

[逐輪交付記錄](../../openspec/changes/unify-data-development-workspace/progress.md)列出前後版本、驗收範圍和未通過項目。每輪連結包含當次七模組操作矩陣。截圖使用隔離資料。正式叢集的外部驗收仍依[原調度規格第 9.4 項](../../openspec/changes/offline-task-scheduler-and-fine-grained-rbac/tasks.md)追蹤。

|輪次與操作矩陣|複驗重點|畫面證據|
|---|---|---|
|[15](r15/matrix.md)|雙分頁衝突與安全另存|[比較](r15/r15-compare.png) · [手機副本](r15/r15-mobile-copy.png)|
|[16](r16/matrix.md)|資料源開稿與撤權|[指定來源](r16/r16-task85.png) · [受限環境](r16/r16-restricted.png)|
|[17](r17/matrix.md)|編輯面積與輸出歷史|[改前](r17/r17-before-final.png) · [改後](r17/r17-after-final.png)|
|[18](r18/matrix.md)|元件、作業巡檢和拓撲|[概覽](r18/r18-light-ops.png) · [手機](r18/r18-watchphone.png)|
|[19](r19/matrix.md)|換版失效的恢復路徑|[提示](r19/r19-warn.png) · [返回](r19/r19-back.png)|
|[20](r20/matrix.md)|資料庫選擇與手稿保護|[切換](r20/r20-switch.png) · [保留](r20/r20-retained.png)|
|[21](r21/matrix.md)|手動規則、計算作業、權限|[模板](r21/r21-preset.png) · [焦點](r21/r21-focus.png)|
|[22](r22/matrix.md)|瀏覽與跨頁保稿|[改前](r22/r22-nav-before.png) · [改後](r22/r22-nav-after.png)|
|[23](r23/matrix.md)|字體偏好、登入排版|[改前](r23/r23-login-before.png) · [改後](r23/r23-login-after.png)|
|[24](r24/matrix.md)|503 筆任務無匹配時清空舊圖|[改前](r24/r24-none-before.png) · [改後](r24/r24-none-after.png)|
|[25](r25/matrix.md)|1366px 下 Doris 編輯器寬 585 → 903px|[改前](r25/r25-doris-before.png) · [改後](r25/r25-doris-after.png)|
|[26](r26/matrix.md)|歷史返回不殘留血緣抽屜|[改前](r26/r26-back-before.png) · [改後](r26/r26-back-after.png)|
|[27](r27/matrix.md)|作業更新時間與合成資料修正|[原值警示](r27/r27-incident-clock.png) · [同一時刻](r27/r27-time-after.png)|
|[28](r28/matrix.md)|手動日環比產稿與全域權限確認|[預檢失敗](r28/r28-draft-unavailable.png) · [複查](r28/r28-review.png) · [取消停用](r28/r28-global-phone.png)|

## 第 29 至 35 輪

[逐輪操作與重啟紀錄](independent-review-r29.md) · [授權集群驗收](../../openspec/changes/track-platform-quality-acceptance/review.md)

| 輪次與矩陣 | 實際流程 | 畫面 |
|---|---|---|
| [29](r29/matrix.md) | 從集群追查引用及精確編號 | [原版](r29/r29-registry-before.png) · [改版](r29/r29-registry-after.png) |
| [30](r30/matrix.md) | 手動規則產稿、複查和取代 | [複查](r30/r30-review-after.png) · [確認](r30/r30-replace.png) |
| [31](r31/matrix.md) | 從手機拓撲到實例、返回手動審核 | [手機](r31/r31-375-after.png) · [保留複查](r31/r31-resumed.png) |
| [32](r32/matrix.md) | 日誌搜尋、Worker 資源限制及失敗分類 | [無匹配](r32/r32-no-log.png) · [實機證據](r32/worker.md) |
| [33](r33/matrix.md) | 從值班巡檢進入作業及資產 | [巡檢](r33/r33-ops-after.png) · [作業](r33/r33-jobs-after.png) |
| [34](r34/matrix.md) | INSERT 目標命名、重複編碼、試跑條件 | [命名](r34/r34-target-after.png) · [試跑](r34/r34-trial.png) |
| [35](r35/matrix.md) | 清除定位保留搜尋、返回巡檢、單一草稿捨棄 | [切換類別](r35/r35-switch-fresh.png) · [捨棄確認](r35/r35-discard-phone.png) |

## 第 36 至 43 輪

[Chrome 獨立操作、重啟版本及實測限制](independent-review-r36.md) · [引擎與生產驗收](../../openspec/changes/track-platform-quality-acceptance/review.md)

| 輪次與矩陣 | 實際流程 | 證據 |
|---|---|---|
| [36](r36/matrix.md) | 作業失敗原因、長名與手機首屏 | [改前](r36/r36-mobile-before.png) · [改後](r36/r36-mobile-after.png) |
| [37](r37/matrix.md) | 查詢集群消失、異序回應、重試與保稿 | [目標消失](r37/r37-missing.png) · [恢復](r37/r37-restored.png) |
| [38](r38/matrix.md) | 逐一切換五種角色，核對按鈕及 API | [手機](r38/r38-375-after.png) · [桌面](r38/r38-wide-after.png) |
| [39](r39/matrix.md) | SQL 逾時與遠端取消分開核對 | [日誌](r39/r39-run-after.png) · [Doris 誤判](lab-olap36/R39.md) · [Spark](lab-hs36/R39.md) |
| [40](r40/matrix.md) | 同次取消證據、隔離任務重試及手動核對 | [Doris 修正](lab-olap36/R40.md) · [規則](r40/r40-rules-after.png) |
| [41](r41/matrix.md) | 阻止部分執行後自動重播，批次與手機確認 | [單筆](r41/r41-review-combined.png) · [批次](r41/r41-batch-combined.png) · [調度器到 Doris](lab-olap41/R41.md) |
| [42](r42/matrix.md) | 作業與來源、輸出之間的排障往返 | [輸入](r42/r42-bindings-source.png) · [輸出](r42/r42-return-sink.png) |
| [43](r43/matrix.md) | 依可見範圍呈現符合筆數、用途及探測狀態 | [輸出](r43/r43-zh-TW-sink-after.png) · [無匹配](r43/r43-zh-TW-empty-after.png) · [空環境](r43/r43-zero.png) |

## 第 44 輪起逐頁操作

[Chrome 獨立複驗、重啟紀錄及未驗項目](independent-review-r44.md) · [生產驗收狀態](../../openspec/changes/track-platform-quality-acceptance/review.md)

| 輪次 | 審查重點 | 選讀 |
| --- | --- | --- |
| [44](r44/matrix.md) | 手機導覽與鍵盤 | [更多](r44/r44-menu-after.png) · [排程到 Spark](lab-hs44/README.md) |
| [45](r45/matrix.md) | 手動規則及 HBase 維表補件 | [返回](r45/r45-restore.png) · [取消回報時序](lab-hs45/README.md) |
| [46](r46/matrix.md) | 特徵編輯與查閱分流 | [範例](r46/r46-templates-after.png) |
| [47](r47/matrix.md) | HBase 範圍求交、文字及二進位鍵續頁 | [六項差異](lab-hbase44/R44.md) · [實機複測](lab-hbase44/R47.md) |
| [48](r48/matrix.md) | 值班首屏與失敗作業追查 | [關聯](r48/r48-375-unknown-after.png) · [匯率實測](lab-lookup48/R48.md) |
| [49](r49/matrix.md) | 換帳戶及直達路徑 | [登入](r49/r49-home-after.png) · [Kafka 與 Flink](lab-kafka49/README.md) |
| [50](r50/matrix.md) | HBase 工作區、前後翻頁及錯誤重試 | [手機](r50/r50-phone-after.png) · [桌面](r50/r50-work-after.png) |
| [51](r51/matrix.md) | Kafka 重試、分區樣本與有序標頭 | [錯誤](r51/r51-375-error-after.png) · [實機證據](lab-kafka49/R51.md) |
| [52](r52/matrix.md) | 多欄匯率選擇、草稿與兩端計算 | [舊稿](r52/r52-stale.png) · [金額對照](lab-lookup52/R52.md) |
| [53](r53/matrix.md) | 開發工作區面板與可用高度 | [1366](r53/r53-1366-after.png) · [375](r53/r53-phone.png) |
| [54](r54/matrix.md) | 叢集表單、返回焦點與字體預覽 | [手機](r54/r54-375-after.png) · [進階](r54/r54-advanced.png) |

## 第 55 輪起逐頁操作

[重啟核對、獨立複驗和缺口](independent-review-r44.md) · [三路金額比較](lab-lookup52/R56.md) · [兩個實體引擎的 SQL 驗收](lab-lookup52/R57.md)

| 輪次 | 審查重點 | 選讀 |
| --- | --- | --- |
| [55](r55/matrix.md) | 舊多欄草稿及人工確認 | [改前](r55/r55-375-before.png) · [改後](r55/r55-375-after.png) · [重新選欄](r55/r55-reselect.png) |
| [56](r56/matrix.md) | 匯率缺值、維表重複與對帳 | [按幣別](r56/r56-zh-TW.png) · [按渠道](r56/r56-channel.png) · [對帳異常](r56/r56-conflict-zh-TW.png) |
| [57](r57/matrix.md) | 事件計數與控制字元 | [原稿](r57/r57-before.png) · [出金](r57/r57-zh-TW.png) · [入金](r57/r57-deposit.png) |
| [58](r58/matrix.md) | 導覽與執行節點 | [桌面](r58/r58-desktop-after.png) · [手機](r58/r58-mobile-after.png) · [混合心跳](r58/r58-mixed.png) |
| [59](r59/matrix.md) | 新建作業及防重送 | [手機](r59/r59-phone-after.png) · [保留設定](r59/r59-discard.png) · [同碼](r59/r59-collision.png) · [斷線](r59/r59-lost.png) |
| [60](r60/matrix.md) | 訂閱、作業草稿與重回補 | [改前](r60/r60-phone-before.png) · [改後](r60/r60-phone-after.png) · [繼續新建](r60/r60-resume.png) · [等待部署](r60/r60-deploy.png) |
| [61](r61/matrix.md) | 知識庫搜尋、延遲與恢復 | [改前](r61/r61-phone-before.png) · [改後](r61/r61-phone-after.png) · [讀取失敗](r61/r61-error-after.png) · [查詢順序](r61/r61-race-after.png) |

## 第 62 輪 · 草稿往返與來源預檢

[獨立驗收與下一輪待辦](independent-review-r62.md) · [七模組、四語及回收矩陣](r62/matrix.md) · [實體引擎重現方法](lab-olap41/README.md)

更新作業保留焦點，明確捨棄新建設定仍可返回特徵草稿。從 #85 進入開發，識別 INSERT 的寫入表並採用後可填入任務編碼。獨立 StarRocks 預檢兩次保留 403 和專用診斷。Doris 四個 CRON 實例的五筆派發識別相符。純 UI 站五項零寫入檢查與原本的單筆寫入驗收各自通過。StarRocks 成功派發與生產負載尚未完成。

[更新完成](r62/r62-update-phone.png) · [捨棄確認](r62/r62-dialog-phone.png) · [返回草稿](r62/r62-discard-phone.png) · [預檢提示](r62/r62-identity-phone.png)

## 第 63 輪 · 手機製作 AI 特徵與離線草稿

[同模型對照與實測結果](independent-review-r63.md) · [七模組與四語矩陣](r63/matrix.md) · [手機輸入](r63/r63-ai-375-470-ready-after.png) · [試算](r63/r63-sample-375.png)

修正結果表衝突後，三日最大出金的六種表述均能首輪產稿。隔離站完成手機尺寸的真模型操作，主站三個只讀離線草稿均未啟用。Windows 重啟後主站與手機入口已恢復，既有兩個 Flink 作業沒有新心跳。

## 第 64 輪 · 逐筆折 U、獨立測試與主站合成指標

[獨立驗收](independent-review-r64.md) · [七模組矩陣](r64/matrix.md) · [測試計畫](independent-qa64/test-plan.md) · [缺陷清單](independent-qa64/findings.md) · [合成指標與時段驗證](lab-soak64/README.md)

原句與修改為近 30 日均可直接產稿。主站 #4–6 已按五分鐘週期排程。保留日誌串讀、排隊飢餓與依賴順序三項阻斷，以及一次發布失敗的診斷缺口。

## R65–67 數據開發

[產品與同業工作流程](development-workflow-review.md) · [R65 運維與發布](r65/matrix.md) · [R66 集成設計](r66/matrix.md) · [R67 瀏覽器與資料庫驗收](independent-review-r67.md) · [專案產品審查技能](../../.agents/skills/bdp-product-review/SKILL.md)

候選版按同一批次驗收，主站仍按 R64 的連續觀測計畫核對。

## R68 多份實時集成設計

[雙分頁競寫、四語窄屏與候選聯合複驗](r68/matrix.md) · [手機清單](r68/zh-TW-375-list.png) · [修訂衝突](r68/conflict.png)

原單稿可重開，命名後另存。設計清單仍限同一瀏覽器、站點、帳號與環境。
