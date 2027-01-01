# data-development Specification

## Purpose

工程師可在授權環境探索可用離線來源、建立穩定任務、核對實際執行條件，並在同一工作區切換批次開發、實時集成與運維而不丟失進度。

## Requirements

### Requirement: 授權離線資產
系統 SHALL 以環境、權限、資產用途、引擎、物理叢集與庫區分開發和執行資格，不傳回憑證。

#### Scenario: 未映射的有效來源
- **WHEN** 已授權使用者挑選已驗證的 Doris 離線資產
- **THEN** 能存草稿與解析血緣，缺少 Worker 映射時不能試跑、發佈或派發

#### Scenario: 不可用的來源
- **WHEN** 無權限、來源衝突、未驗證、空集合或服務異常
- **THEN** 使用者可識別原因與下一步，重讀不得抹除草稿，結果庫不得充當離線來源

### Requirement: SQL 身份建議
系統 SHALL 只採用可靠的寫入目標，保留手填內容和已儲存的身份。

#### Scenario: 目標不唯一
- **WHEN** 有多個寫入表或只有讀表
- **THEN** 提供明確選擇或提示人工命名，不能推測讀表為寫入目標

### Requirement: 統一開發入口
系統 SHALL 保留既有連結、環境隔離、四語、鍵盤與手機操作。

#### Scenario: 由批次轉向集成
- **WHEN** 使用者有集成作業權限
- **THEN** 可開啟實際的作業建立流程及既有作業，返回編輯器保留同環境草稿


#### Scenario: 暫無可補算的版本
- **WHEN** 環境沒有已發佈任務
- **THEN** 引導先發佈，沒有對應權限時不提供無效入口，說明執行節點是否啟用和連接

#### Scenario: 建立集成
- **WHEN** 工程師搜尋開發或資產、建立實時作業
- **THEN** 僅列出授權資產，必須主動選取來源、目標與叢集，並可查知無法啟動的原因

#### Scenario: 必填資料不完整
- **WHEN** 從折疊面板或手機保存空草稿
- **THEN** 展開並聚焦首個錯誤，逐欄修復即移除提示，多張草稿可分辨

### Requirement: 資料上下文與操作密度
系統 SHALL 說明未匹配任務、來源狀態、每個叢集健康，並維持查詢結果和庫的一致性。

#### Scenario: 不同實例及資料庫
- **WHEN** 部分資產異常或切換資料庫
- **THEN** 逐項標示可用性，不混入其他實例的健康或舊庫的結果

#### Scenario: 可掃讀與可操作
- **WHEN** 工程師在 1366 或 390 寬度以鍵盤或觸控處理多筆記錄
- **THEN** 主要操作可到達且狀態可辨，使用截圖和量測核對

#### Scenario: 暫時斷線
- **WHEN** 權限查詢失敗或服務重啟要求重新登入
- **THEN** 不顯示未授權的資料，僅同一分頁、原帳號、環境與授權重新通過時允許復原髒稿。登出、撤權或切換環境不得復原，腳本不得持久化

#### Scenario: 採樣不足
- **WHEN** 沒有 Flink 容量指標或有效延遲樣本不足兩次
- **THEN** 未知容量顯示「—」，不以作業並行度推估，時序只用不同時間的真值，容量文字不得截斷

### Requirement: 並行編輯與復原
系統 SHALL 保留本地編輯及伺服器已提交的修訂，讓有權限的使用者比對及另存。

#### Scenario: 第二個分頁或復原稿已過期
- **WHEN** 其他分頁先提交新版本
- **THEN** 能比較新舊 SQL 和設定，保留本地或另存新身份，不自動覆蓋

### Requirement: 來源直達開發
系統 SHALL 僅對當前環境授權的可用離線資產提供準確入口。

#### Scenario: 來源切換與可用性
- **WHEN** 使用者從 Doris 離線資產啟動開發
- **THEN** 核對資產、引擎、庫和實體叢集，保留既有稿並提示未映射處理方式。禁止結果庫或失效選擇帶入

#### Scenario: 大量資料與異常
- **WHEN** 使用者搜尋長清單或重試失敗操作
- **THEN** 目標可達且上下文正確，記錄實測成本，不以模擬回應認定叢集通過

#### Scenario: 編輯與監測
- **WHEN** 在有資料的庫編輯、檢閱輸出或巡檢實例
- **THEN** 可在工作區直接辨認運算目標、切換已授權日誌和參數預覽、按需展開設定，概覽可找到異常實例和實際可用的下一步


### Requirement: 數據瀏覽的手寫 SQL 保護
系統 SHALL 僅在同一分頁、身分、環境和授權範圍內保留手寫查詢，不將內容或歷史持久化至瀏覽器儲存。

#### Scenario: 切換頂層模組與瀏覽器返回
- **WHEN** 在 Doris 或 HBase SQL 編輯後前往概覽再返回數據瀏覽，或按瀏覽器上一頁
- **THEN** 保留原分頁、連線和編輯內容，隱藏期間不定時刷新或自動執行 SQL

#### Scenario: 主動替換或丟棄
- **WHEN** 選擇範例、歷史、資料表 SQL，或離開會丟稿的分頁與叢集
- **THEN** 站內確認框說明來源，預設取消，Escape 可取消並回到原控制，確認取代也不執行 SQL

#### Scenario: 權限範圍改變
- **WHEN** 登出或切環境獲確認，或帳號權限被撤回
- **THEN** 清除舊視圖、待確認操作與原稿，撤權不能被對話框阻擋，重新取得權限不恢復舊稿


### Requirement: 本機排版與登入
系統 SHALL 分別處理介面與程式碼的字體選擇，限本機資源並保留語言適配與系統回退。

#### Scenario: 在既有稿件中調整字體
- **WHEN** 使用者預覽、取消、還原或套用介面與程式碼字體
- **THEN** 取消不寫偏好，套用後重開有效，表單、編輯器、日誌和 SQL 手稿維持可用

#### Scenario: 修正登入輸入
- **WHEN** 互動式提交缺漏必填欄位或登入失敗
- **THEN** 顯示必要修正訊息並定位，不顯示框架版本和技術展示，不改伺服器驗證

### Requirement: 按業務流程檢驗可用性
系統 SHALL 依權限提供可達的異常定位、來源開發與規則處理路徑。

#### Scenario: 從摘要前往處理
- **WHEN** 使用者處理作業異常、查看資料來源或建立特徵
- **THEN** 可確認操作對象、缺漏條件和可用的下一步。缺必要授權或無法執行時不觸發有風險動作


### Requirement: 作業更新時間可核對
系統 SHALL 在巡檢和計算作業以一致方式顯示可追溯的最近更新時間，明示異常，保留原始絕對時間。

#### Scenario: 作業時間來自未來或無有效值
- **WHEN** 概覽與作業檢視同一筆作業時間，收到明顯超前或無效的時間
- **THEN** 兩處均能辨認超前或缺值，無須猜測時區，不以固定偏移覆蓋紀錄


### Requirement: 保留工作區切換
系統 SHALL 在離開編輯或運維子視圖時移除該視圖的浮層及鍵盤焦點限制，同身分、權限與環境下保留編輯稿件。

#### Scenario: 開啟血緣後使用瀏覽器返回
- **WHEN** 未儲存 SQL 的血緣抽屜開啟時使用瀏覽器返回，再往前
- **THEN** 目的頁不出現舊操作，返回編輯時手稿不變，使用者可自行再開血緣，不自動核對或執行


### Requirement: 手動特徵規則預檢與草稿
系統 SHALL 區分驗證工具不可用與規則不合法，產生草稿和正式部署必須為不同操作。

#### Scenario: 內建模板通過驗證
- **WHEN** 合成來源具備模板欄位、有效結果庫且兩種腳本預檢皆成功
- **THEN** 產生待複查草稿並定位，使用者可回到需求，不自動確認、部署、產生回補或調度

#### Scenario: Python 靜態分析不可用
- **WHEN** 服務拒絕產稿並指出 PYTHON_AST_UNAVAILABLE
- **THEN** 保留輸入、說明需管理員檢查 Python 驗證環境，不暴露內部路徑，不放寬預檢


### Requirement: 叢集引用排查與返回
系統 SHALL 分開顯示註冊狀態、預設用途、探測與已知引用，支援篩選、查看關聯物件及返回。

#### Scenario: 引用不可讀
- **WHEN** 使用者無權限、讀取中或載入失敗
- **THEN** 分別提示，不將缺值當成零，不暴露受限物件或開啟未授權操作

#### Scenario: 有直接引用或為預設叢集
- **WHEN** 查看已知引用及管理選項
- **THEN** 事先顯示風險，詳情返回時維持原篩選和焦點

### Requirement: 分段產稿及調度排障
系統 SHALL 在編寫、複查及排障各步驟保留授權內的必要上下文，不自動執行有副作用的操作。

#### Scenario: 手機複查與排障
- **WHEN** 從已生成的規則回到編寫，或由拓撲聚焦任務查看實例
- **THEN** 可辨識當前來源、目標或任務，並能返回，無實例時正確提示，不自動部署或補跑


### Requirement: Worker 資源與取消可靠性
系統 SHALL 在容器配額無法證實生效時拒絕運行腳本，並在取消後有界清理與核對殘留，不提升權限。

#### Scenario: 引擎接受配置但配額無效
- **WHEN** 執行環境未套用要求的資源上限
- **THEN** 不執行使用者工作負載並回報原因

#### Scenario: 取消時引擎停止接近期限
- **WHEN** 容器等待停止或清除命令逾時
- **THEN** 在獨立有界期限核對該次容器狀態，無法證實清除時回報失敗


### Requirement: 受保護 SQL 連線錯誤
Worker SHALL 保持 TLS、集群身分與授權檢查，將連線或識別失敗以不含伺服器細節的代碼傳回。

#### Scenario: HS2 連線或 OLAP 身分檢查失敗
- **WHEN** TLS 驗證失敗或無權核對物理集群
- **THEN** 拒絕執行，關閉未完成的連線，原始錯誤分類不得被清理例外覆蓋


### Requirement: 值班巡檢與受影響物件
系統 SHALL 分開未知、已確認異常與健康狀態，依授權提供關聯篩選與排查，保留缺少執行映射時的合法開發入口。

#### Scenario: 診斷關聯作業
- **WHEN** 使用者由異常集群查看其已綁定作業
- **THEN** 清單保留範圍，區分作業狀態與依賴健康，使用者可查看明細及返回，不自動觸發工作負載


### Requirement: 新任務命名及執行條件
系統 SHALL 解釋建議編碼與寫入表之間的關係，保留手填與已儲存任務的身分，並說明不可執行時的下一步。

#### Scenario: 使用已存在的輸出表名稱
- **WHEN** 從已授權的 Doris 離線來源建立草稿，解析所得寫入表名稱已用於其他任務
- **THEN** 指出重複及可行修正，使用者確認後才套用，保留 SQL 且不自動執行


### Requirement: 巡檢與來源目標分離
系統 SHALL 以精確目標呈現來源，保留使用者自行輸入的篩選，返回同環境的原項目並恢復焦點。

#### Scenario: 從巡檢查看結果庫再切至離線庫
- **WHEN** 使用者由作業選擇某一結果庫，然後改選離線庫
- **THEN** 不保留外部指定的結果庫搜尋條件，清除文字可保留分類，返回能找回原作業


### Requirement: 個別未存分頁的保護
系統 SHALL 在站內指出要捨棄的分頁並預設保留，整頁離開仍由瀏覽器保護。

#### Scenario: 關閉非作用中的草稿
- **WHEN** 開啟兩個未存分頁，關閉第一個分頁
- **THEN** 取消回到原按鈕，明確捨棄只關閉第一個分頁，第二個分頁的內容保留


### Requirement: 值班作業巡檢
系統 SHALL 讓使用者由清單分辨作業結果及已知故障，並可回到原列；手機以資訊優先。

#### Scenario: 多筆失敗作業
- **WHEN** 以 375×812 查看十二筆含多種故障的作業
- **THEN** 預設至少三列完整可讀，可檢視下一步、展開詳情、搜尋排序及依權限建立作業

### Requirement: 集群清單變更時的查詢範圍
系統 SHALL 防止清單刷新或舊回應默默更換執行集群，解除授權時清空結果。

#### Scenario: SQL 手稿使用的集群消失
- **WHEN** 原目標消失或清單更新失敗
- **THEN** 同權限時保留可複製的手稿，未重新確認有效目標前禁止執行，重試不得自動送出手稿


### Requirement: 窄螢幕角色授權查核
系統 SHALL 在窄螢幕顯示完整角色名稱、資源狀態與按鈕和 API 的共同條件，保留桌面矩陣及敏感操作確認。

#### Scenario: 查核發佈
- **WHEN** 在 375 寬搜尋發佈並選擇角色
- **THEN** 可直接看見兩層是否滿足，查核過程不提交變更

### Requirement: SQL 取消日誌
Worker SHALL 限於引擎有確切證據的取消情境辨識查詢中斷。控制面保留實際取消、逾時或未確認結果。

#### Scenario: Doris 報告通用錯誤
- **WHEN** 一般 1105 或未確認的取消與 SQL 失敗同時出現
- **THEN** 不得僅以代碼或請求推論引擎取消成功，不得將失敗改報成功


### Requirement: SQL 逾時重試邊界
控制面 SHALL 只在相同派發的 SQL 中止具有明確證據且滿足既有冪等、次數、版本及狀態條件時，才允許 SQL 逾時自動重試。

#### Scenario: 舊工作節點僅回 TIMEOUT
- **WHEN** 已發佈任務宣告冪等但遠端取消缺少證據或紀錄互相矛盾
- **THEN** 保留逾時狀態，不建立自動重試，手動處理前提示先核對遠端及已完成寫入

### Requirement: 保護可能已寫入的語句
SQL 嘗試在已有語句完成跡象後失敗或逾時，調度器 SHALL 保留終態，禁止自動重播。人工重跑 SHALL 在送出前說明原範圍和重複寫入風險。

#### Scenario: 先前語句回報零列
- **WHEN** Hive 第一個語句回報零列，後續逾時且遠端取消已確認
- **THEN** 即使任務聲明冪等仍停止自動重試，保留原始紀錄與風險提示

#### Scenario: 未載入整個批次
- **WHEN** 操作者無日誌權限或只載入部分實例
- **THEN** 從當前環境的完整批次核對原版本、失敗及逾時範圍，確認前可取消，不推論已回滾

### Requirement: 從作業追查綁定資產
作業詳情 SHALL 分開輸入與輸出，支援依權限精確檢視並返回，保留同作用域的排序、篩選和展開項目。

#### Scenario: 從失敗作業檢查輸出
- **WHEN** 操作者從已篩選的失敗作業前往一個已核對的結果庫再返回
- **THEN** 精確定位結果庫，返回恢復原作業及焦點，不覆蓋原本的資產搜尋

#### Scenario: 權限或環境變動
- **WHEN** 資料源授權撤回、身分改變或使用者切換環境
- **THEN** 不延用舊資產或作業的導覽上下文，無權限時不產生資產操作入口

### Requirement: 資產數量及探測語義
資產檢視 SHALL 於指定資產、一般篩選及無符合結果時顯示符合數與權限內總量，探測使用與關聯作業一致的本地化文字。

#### Scenario: 從作業檢視結果庫
- **WHEN** 在可見五筆資產中從計算作業指定一個結果庫
- **THEN** 呈現一筆符合及五筆總量，結果庫標示用途，未知探測不解讀為失敗，返回時保留原篩選與焦點

### Requirement: 穩定且依權限可達的行動導覽
平台 SHALL 保持同一權限集內的行動入口與位置穩定，於頁首與導覽清楚指示目前模組，提供鍵盤可操作的更多選單。

#### Scenario: 從日文手機切換到管理
- **WHEN** 在 375px 寬度由資產頁打開更多並選擇有權限的管理頁
- **THEN** 常用入口維持原位，未裁掉標籤，當前頁可辨認，更多仍可回到其他可見模組

#### Scenario: 關閉、撤權與視窗變更
- **WHEN** Esc 關閉、權限變動或視窗改為桌面
- **THEN** 不停留在隱藏的對話框，不顯示未授權模組；關閉後焦點可繼續操作


### Requirement: 從手動特徵補齊匯率依賴
系統 SHALL 依產稿引擎的實際條件提示維表缺口，區分產稿、探測及正式部署，依有效權限提供精確、可返回的資產清單。

#### Scenario: 編輯 USD 模板後查看缺件
- **WHEN** 編輯後仍要求匯率且未選取可用維表
- **THEN** 阻止產稿，有權者可查看 HBase 熱查維表與符合總數，新增僅預選類型，回程保留篩選、選項和焦點

#### Scenario: 一般自訂需求
- **WHEN** 使用者輸入不需查表的需求且沒有選取維表
- **THEN** 不自動綁定維表，不因缺匯率表或探測未知而封鎖產稿，部署仍經既有檢查


### Requirement: 實時特徵的可用下一步
系統 SHALL 在空清單提供目前授權可完成的下一步，清楚分開預覽、產稿、確認與模型狀態。

#### Scenario: 有查看權、無產稿權
- **WHEN** 開啟空白特徵清單、規則模板或知識庫
- **THEN** 可查看規則範例與有權查閱的資料，沒有無法完成的編輯或重建指示

#### Scenario: 模型不可用或無對話權
- **WHEN** 查看 AI 或歷史記錄
- **THEN** 能辨認狀態，沒有無法送出的對話編輯、新建或送出入口，不丟棄現有文字


### Requirement: HBase 前綴範圍與無損續頁
平台 SHALL 對 HBase 查詢取條件交集，使用不透明游標無損續頁且不混用顯示鍵與文字起點。

#### Scenario: 含二進位列鍵的續頁
- **WHEN** 有下一頁與有效 nextCursor
- **THEN** 續頁只送 cursor、原 prefix 與 limit，保留手動輸入文字的空白與反斜線，區分顯示相同的文字及二進位列

#### Scenario: 切換條件或回應晚到
- **WHEN** 更換查詢、頁大小、資料表、命名空間、叢集或環境
- **THEN** 不沿用舊游標或接受舊結果，錯誤不自動回到起點

#### Scenario: 前綴和其他限制
- **WHEN** 以範圍、精確鍵或計數搭配前綴
- **THEN** 僅回傳符合所有限制的列或筆數，無匹配為空


### Requirement: 值班概覽首屏與關聯作業
值班頁 SHALL 優先呈現狀態、探測時間與已知的關聯作業失敗數，不推論故障原因。

#### Scenario: 未探測且有關聯失敗
- **WHEN** 375px 選未知狀態並查看 Kafka
- **THEN** 折疊時可見有權讀取的關聯與失敗數，組件仍是未知，可開失敗作業後回到相同篩選與焦點

#### Scenario: 沒有樣本或無權
- **WHEN** 探測時間、容量或耗時無樣本，或作業權限不足
- **THEN** 不顯示虛構數量及誤導排查提示，無權時看不到作業數與跳轉


### Requirement: 登出後的獨立入口與同身分回程
系統 SHALL 在明確登出後放棄舊回程，在同身分過期登入和主動開啟網址時保留回程並依新權限核對。

#### Scenario: 從管理頁登出後改用唯讀者登入
- **WHEN** 新身分不具管理權
- **THEN** 進入可見的預設模組，不載入舊管理畫面或上個身分的資料

#### Scenario: 直接開啟受限頁
- **WHEN** 未登入者主動開啟管理頁且登入後仍無權
- **THEN** 顯示拒絕與有權入口，其他合法深連結仍可到達


### Requirement: HBase 查詢工作區與回頁
系統 SHALL 提供可返回且可查核的 HBase 分頁及鍵檢視，無可用目標時依授權指引。

#### Scenario: 讀取第三頁後返回
- **WHEN** 查詢沿用原範圍按上一頁
- **THEN** 沿用原文字起點或該頁既有游標，網路錯誤仍保留所在頁面，切換條件即清除歷史

#### Scenario: 手機有表或沒有叢集
- **WHEN** 使用者開啟 HBase 資料瀏覽
- **THEN** 有表時查詢優先，目錄可展開，鍵盤可讀、可複製鍵值。沒有叢集時不顯示無效選單，僅有權者能前往管理


### Requirement: Kafka 讀取狀態、取樣與重複標頭
平台 SHALL 依 Kafka 實際讀取狀態呈現主題、概覽與消費組，清楚標註樣本和有序標頭。

#### Scenario: 主題尚未載入或失敗
- **WHEN** 讀取、連線失敗或使用者重試
- **THEN** 不同時顯示零筆、建立或選擇提示。重試只讀且不採納過期回應，成功空清單才可顯示零

#### Scenario: 跨分區有界樣本
- **WHEN** 顯示多分區訊息或截斷結果
- **THEN** 說明掃描範圍限制，不宣稱完整時間排序，依序保留重複與空值標頭並支援舊回應


### Requirement: 明確指定手動特徵的匯率欄位
平台 SHALL 將匯率欄位繫結在維表及草稿快照，供模板、試算和後續運算一致使用。

#### Scenario: 多欄維表
- **WHEN** 使用者選取多個合法欄位的維表
- **THEN** 明確選取前不可產稿，切換維表不沿用原選擇，重複欄名只算一次。單欄可預填

#### Scenario: 變更匯率欄位
- **WHEN** 欄位異動或原有選擇不再有效
- **THEN** 舊草稿必須重新產生才可確認變更，顯示所用快照與缺值及快取限制，既有版本不變


### Requirement: SQL 工作區高度與獨立捲動
平台 SHALL 依當前視窗分配開發工作區，保留未存 SQL 與所有可達操作。

#### Scenario: 側欄與基本設定同時展開
- **WHEN** 使用者從資產開稿、依寫入表填名，改變桌面視窗大小
- **THEN** 在 1280×720、1366×768 和 1440×900 中，開發導覽不被頁首蓋住，預覽入口在可見範圍，內部能獨立捲動

#### Scenario: 切換輸出與專注
- **WHEN** 展開、拖動、最大化、還原、收合或改用鍵盤
- **THEN** 原 SQL 不變，工具列與回復入口仍可達，手機能切換任務和屬性


### Requirement: 叢集註冊與返回資料瀏覽
平台 SHALL 支援從資料瀏覽定位到對應類型的叢集登錄，保留返回位置與焦點。

#### Scenario: 從 HBase 進入管理
- **WHEN** 有權的使用者進入管理後開啟註冊表單
- **THEN** 預設目前類型且可查環境，鍵盤可操作必填欄位與進階提示，取消返回註冊按鈕，無自動提交或測試連線

#### Scenario: 從管理返回
- **WHEN** 從瀏覽進入後選擇返回或使用瀏覽器返回
- **THEN** 還原同作用域的來源分頁與焦點，一般管理入口不顯示特定返回動作，未授權者不取得控制


#### Scenario: 字體視窗跨桌面與行動斷點
- **WHEN** 開啟字體偏好後調整視窗，取消時原入口已隱藏
- **THEN** 字體預覽還原，焦點返回可見的帳號或更多入口


### Requirement: Review the actual FX conversion before accepting a draft
Draft revision and confirmation SHALL reject ambiguous or drifted FX bindings without rewriting the reviewed selection. The review sheet SHALL surface the actual column and the effect of a missing rate for applicable templates.

#### Scenario: Legacy selection has no proof
- **WHEN** a legacy draft has no pinned qualifier and the lookup has multiple choices
- **THEN** editing or confirming requires regeneration even if the first column still matches the summary

#### Scenario: Reordered lookup
- **WHEN** a pinned column still matches the reviewed table and column after reordering
- **THEN** preserve that selection and show its impact without substituting a different column


### Requirement: Distinguish missing and conflicting exchange rates
Generated templates SHALL preserve transaction multiplicity, exclude missing currency groups and distinguish absent rates from conflicts. The review and verification UI SHALL identify applicable rules and avoid presenting older verification results as current.

#### Scenario: Matched conflicting rates
- **WHEN** a matched currency has contradictory rates or both null and populated rates
- **THEN** baseline and verification stop and verification offers the reviewed binding and previous evidence

#### Scenario: Count and missing currency
- **WHEN** counting qualifying events or grouping by currency
- **THEN** count each retained event once and exclude blank currency groups without implying that an excluded row contributes zero


### Requirement: Describe qualifying event counts and trim both currency boundaries
New COUNT definitions SHALL describe one count per retained event and preserve the reviewed lookup for conflict checks. SQL normalization SHALL remove surrounding U+0000–U+0020 characters without altering interior or non-breaking spaces.

#### Scenario: Withdrawals with a lookup
- **WHEN** generating a count for positive withdrawals with a lookup
- **THEN** show COUNT(1), amount and withdrawal filters, and the retained verification binding without describing a converted amount

#### Scenario: Both ends padded
- **WHEN** fact and lookup currency values contain spaces and tabs on both ends
- **THEN** match equivalent keys and flag differing rates even on engines that replace only the first match


### Requirement: Keep navigation readable and distinguish local dispatch from worker reports
Navigation SHALL retain its width, keyboard focus and stored state while exposing a full accessible product name. Operations SHALL distinguish local scheduling from platform reports, failed reads, stale records and clock skew.

#### Scenario: Local scheduling disabled
- **WHEN** this server is disabled but the platform supplies worker records
- **THEN** retain the records and describe heartbeat age and concurrency limits without implying remaining capacity

#### Scenario: No reliable records
- **WHEN** worker data is loading, unavailable or empty
- **THEN** distinguish each state without an empty table or fabricated counts

#### Scenario: Sidebar language or font changes
- **WHEN** using a long label or a non-default font
- **THEN** keep the full navigation name readable and preserve editor space


### Requirement: Prevent implicit reuse of compute jobs
Creating a compute job SHALL reject a reused environment-scoped code without modifying the original, including concurrent collisions. The form SHALL guard in-flight submissions and unsaved edits.

#### Scenario: Existing code
- **WHEN** a new request conflicts with an existing job
- **THEN** retain the inputs and allow a different code without an implicit restart

#### Scenario: Ambiguous launch
- **WHEN** submission status is unknown
- **THEN** require inspection and do not retry automatically

#### Scenario: Legacy launch
- **WHEN** an authorized legacy client omits createOnly
- **THEN** retain the guarded inactive-job relaunch contract and reject active attempts


### Requirement: Protect draft activation and distinguish waiting from online
Feature confirmation SHALL validate a known incompatible attempt before consuming the draft and recheck after backfill. The UI SHALL preserve the chosen job identity and distinguish preview, initial activation and rebuilding.

#### Scenario: Selection disappears
- **WHEN** a chosen or bound job disappears or changes state
- **THEN** do not substitute another job or report an unverified online state

#### Scenario: Initial activation and rebuild
- **WHEN** an attachable active attempt exists
- **THEN** allow initial activation while blocking baseline replacement and show the server lifecycle

#### Scenario: Unavailable jobs
- **WHEN** the job list is unavailable or the attempt is uncertain
- **THEN** prevent formal submission and preserve permitted drafting and dry-run paths


#### Scenario: In-app history and unsent job configuration
- **WHEN** an operator returns to a new job after navigating away inside this tab
- **THEN** offer explicit recovery only in the same authenticated environment and permission scope
- **AND** drop selections that cannot be verified, discard the draft on explicit abandon or accepted or uncertain submission, and never initiate a job automatically


### Requirement: Knowledge search reflects current filters and permissions
The knowledge view SHALL display only the latest authorized query and distinguish loading, read failure, empty knowledge and no matching rows.

#### Scenario: Superseded request
- **WHEN** input, status, membership or the visible tab changes
- **THEN** invalidate prior results immediately and ignore stale success and failure including during debounce

#### Scenario: Reader recovery
- **WHEN** a search fails or returns no matches
- **THEN** offer read retry or clearing the filters with predictable keyboard focus and no index maintenance suggestion

#### Scenario: Maintenance during filtering
- **WHEN** an authorized rebuild completes
- **THEN** read only current filters while visible and never retry the write as part of recovery

### Requirement: Independent UI fixture lifecycle
A UI-only fixture SHALL use a fresh local database and verify zero business rows and submissions without changing the dispatch test.

#### Scenario: Read-only teardown
- **WHEN** the UI fixture stops
- **THEN** check business and attempt tables, close temporary listeners and remove only fixture-owned temporary state

### Requirement: Scoped feature return and keyboard continuity
Job navigation SHALL retain its authorized feature origin independently of any saved form.

#### Scenario: Resume and discard
- **WHEN** history returns to the jobs entry and a resumed edit is discarded
- **THEN** preserve the scoped return control without restoring discarded values and distinguish close from keep editing

#### Scenario: Manual update
- **WHEN** a job list update completes
- **THEN** indicate its state while preserving focus including a user-selected new focus

### Requirement: Trusted StarRocks probe refusal
The authenticated worker bridge SHALL preserve HTTP 403 and expose only the fixed identity diagnostic for a matching probe.

#### Scenario: Identity unavailable
- **WHEN** an authenticated STARROCKS_SQL probe returns 403 with an unambiguous FAILED object and CLUSTER_IDENTITY_UNAVAILABLE
- **THEN** show localized trusted source guidance and retain SQL without returning driver details

#### Scenario: Other responses
- **WHEN** any discriminator is absent or different or JSON is ambiguous
- **THEN** retain the existing generic status mapping without forwarding response content

### Requirement: 特徵意圖與實體綁定分離
系統 SHALL 由服務端核准當前明選結果庫，不採用模型指定的落表位置。

#### Scenario: 模型猜測表名
- **WHEN** 本輪明選合法結果庫且模型猜測不同表名
- **THEN** 僅使用核准結果庫產稿，保留來源、作業、欄位、目標與原始程式碼檢查

#### Scenario: 出金最大值補充維度
- **WHEN** 使用者補充既有欄位名
- **THEN** 保留原來的滾動期間、出金類別與最大值，歧義時要求具體澄清

### Requirement: 行動版需求工作區
系統 SHALL 讓授權使用者直接描述需求、查驗口徑、處理失敗，分辨模型、規則與合成樣本。

#### Scenario: 模型不可用
- **WHEN** 無可用模型或本次請求失敗
- **THEN** 保留文字並提供可行動的替代操作，未支援條件不能擅自改用近似規則

#### Scenario: 小螢幕輸入與複核
- **WHEN** 行動裝置輸入需求或開啟鍵盤
- **THEN** 輸入、主要操作及回應可達，產稿前能確認來源與結果庫，缺項明示


#### Scenario: 多筆核准資產與歷史綁定
- **WHEN** 首次輸入時有多個可用來源或結果庫
- **THEN** 對應欄位保留空選項，送出前顯示缺項並聚焦，使用者選擇後保留原輸入
- **AND** 載入既有會話時按有效識別碼還原選擇，已移除的資產不得替換成第一筆

#### Scenario: 舊版結果表衝突且沒有結構化意圖
- **WHEN** 同一組綁定，僅有結果表衝突，原句明確為按用戶統計多日出金最大值，後續只補充欄位
- **THEN** 呼叫模型前重建已知範圍，校驗欄位及期間。其他限制不適用這項修復
- **AND** 若模型仍追問換匯，使用者可選擇以原幣直接比較數值的本機核對，建立草稿須另行操作

#### Scenario: 樣本核對與實際運算
- **WHEN** 內建規則或相符且未編輯的模板使用多日滾動桶
- **THEN** 明示 UTC 今日至今加前 N−1 日、正金額與分組口徑，樣本涵蓋首桶邊界及前一毫秒，不使用業務資料

### Requirement: 核准匯率的逐筆折算
系統 SHALL 在完整的按用戶多日出金最大折 U 需求中先逐筆換算 USD，再按用戶取最大值，保留核准來源及結果庫。

#### Scenario: 會話已有無關舊內容
- **WHEN** 明確給出期間、用戶、出金與最大折算金額
- **THEN** 不沿用無關舊條件，不需呼叫模型，仍按已核准的資產、欄位與時間規則編譯草稿

#### Scenario: 無法唯一確認匯率或條件
- **WHEN** 缺少 currency 或 usd_rate、維表多選、多欄，或出現不支援的限制
- **THEN** 不選取無關欄位、不把需求改成原幣產稿，提供核對路徑

#### Scenario: 一般對話回歸與等待
- **WHEN** 使用者要求按幣種分組、按原值比較或提交一般模型需求
- **THEN** 保留對話與編輯能力，等待時顯示請求與已過時間，未經操作不得重新提交

### Requirement: 調度連續性與排障
系統 SHALL 讓日誌、候選派發和依賴判斷與同一執行快照一致，並使發佈拒絕可區分於重新整理失敗。

#### Scenario: 嘗試編號落後
- **WHEN** 父頁仍顯示第一次嘗試，而第二次已開始
- **THEN** 畫面只載入第一次的日誌，切換後重新從零讀取，過期回覆不覆蓋

#### Scenario: 前段候選均不符合併發條件
- **WHEN** 仍有容量且 256 筆以上受限任務排在可執行工作之前
- **THEN** 在有界分頁中繼續尋找可執行工作，不重複派發或突破容量

#### Scenario: 多個上游部分缺席且已有失敗
- **WHEN** 同一有效依賴集合以不同順序提供
- **THEN** 已知失敗均導致跳過，沒有失敗但未到齊則等待，全部符合才釋放

#### Scenario: 發佈曾被拒絕
- **WHEN** 403 後發生列表更新或另一次發佈
- **THEN** 能區別這次拒絕與其他請求，不推測既有事件的原因，不自動重送或展示原始錯誤

#### Scenario: 成功及等待實例
- **WHEN** 實例回傳異動列數或仍在等待派發
- **THEN** 執行摘要分別標示列數或實際階段，不將建立至更新之間的間隔稱為執行耗時

#### Scenario: 發佈核對
- **WHEN** 開啟已儲存的發佈確認
- **THEN** 依權限列出綁定、解析讀寫表及預計觸發當地時間，缺資料時明示，取消不發佈

### Requirement: 實時集成設計工作區
系統 SHALL 讓使用者在數據開發內設計現有引擎支援的資料流，並分開設計、部署與觀測。

#### Scenario: 頁籤切換與重開
- **WHEN** 使用者有未存 SQL，開啟實時集成，再返回批次
- **THEN** SQL 不遺失，設計路徑可直接開啟及重新整理，已明確儲存的設計可在相同帳號及環境重開

#### Scenario: 來源變更與越權
- **WHEN** 資產缺失、停用、未驗證、版本不符、角色不符或無權使用
- **THEN** 不自動替換資產、沿用舊映射或提交，說明缺失並保留修正入口

#### Scenario: 核對並交接
- **WHEN** 選取合格來源和結果庫並映射候選維度
- **THEN** 顯示登錄格式、啟動位置政策與真實輸出能力，核對和儲存均不提交，另行選擇準備部署才開啟已授權作業表單，觀測不建立作業

### Requirement: 在開發工作區提出可核對的 SQL 建議
平台 SHALL 將候選腳本、未儲存緩衝區、任務草稿和可執行版本分開。明示模型目的地與可選附件，套用前重新核對任務、修訂、方言、來源與選取範圍。

#### Scenario: 助手只改中段
- **WHEN** 使用者在三段 SQL 中選取第二段，開啟助手並同意附上選取的 SQL
- **THEN** 僅附上第二段原文，展示預覽和比對，明確套用才只取代該段，首尾原樣保留，血緣須重新確認，沒有儲存、執行或發佈

#### Scenario: 多選或原稿過期
- **WHEN** 選取不連續、原稿或回填位置已改變
- **THEN** 禁止用整份原稿代替選取或覆寫新稿，提示返回編輯器重選

### Requirement: 由已儲存的任務安全執行單句 SQL
平台 SHALL 在現有任務修訂、映射的目標和操作權限下提交單句的獨立執行快照。可單獨檢視本次結果，不能改寫已存版本。

#### Scenario: 實際寫入前確認
- **WHEN** 使用者執行選取的 INSERT 或帶明確條件的 UPDATE、DELETE
- **THEN** 確認頁顯示實際 SQL、目標與修訂，寫入要求明確勾選。取消時零提交，未確認、過期、目標不符、無篩選更新刪除、DDL 或多句禁止建立實例

#### Scenario: 未知回應與執行定位
- **WHEN** 送出後未收到確定結果，使用者在同一開發工作區重開相同修訂、目標與 SQL
- **THEN** 提醒核對歷史並重新確認寫入，重試沿用相同請求編號。同一請求只產生一個實例，結果超出最近一頁時按任務與實例編號補查，不能顯示其他執行的日誌

#### Scenario: 已選取片段後改為執行全稿
- **WHEN** SQL 編輯器有選取範圍，使用者開啟執行已存全稿
- **THEN** 先明示將忽略選區並顯示整份已保存腳本。須勾選確認才可繼續，取消後保留原選區與草稿

### Requirement: 本機具名實時集成設計
系統 SHALL 在已授權帳號及環境範圍內保存多份可辨識的本機設計，保留既有單份草稿，且不自動啟動作業。

#### Scenario: 重開與切換
- **WHEN** 從已存設計新增另一份設計再開回第一份
- **THEN** 兩份各自保留名稱、修訂、來源、目的及映射，重新整理回到該分頁最後開啟的設計

#### Scenario: 未保存及並行編輯
- **WHEN** 切換時有變更或另一個分頁先更新相同設計
- **THEN** 可取消切換保留輸入，過期版本無法直接覆寫，可另存新設計或重開最新版本

#### Scenario: 舊資料及失效
- **WHEN** 存在舊版單稿，或來源及輸出有異動
- **THEN** 舊稿可讀且原資料保留，顯示失效一端與原因，不自動改選、交接或顯示未授權資料

### Requirement: 安全核對手機選取與執行結果
系統 SHALL 在短視窗中提供可辨識的執行範圍、實例狀態與編輯返回，保留既有確認和權限檢查。

#### Scenario: 寫入未獲回應
- **WHEN** 使用者核對後送出，回應遺失或伺服器 5xx，重新開啟時僅顯示名不同
- **THEN** 仍需重新確認寫入並沿用原請求編號，若實際目標或 SQL 不同須另行審核，明確 SQL 拒絕不提示未知

#### Scenario: 選取失敗與回看
- **WHEN** 單句送出後進入排隊、執行或失敗
- **THEN** 定位正確實例，可辨識有證據的等待和嘗試時間，能回看本頁送出內容，編輯已變不誤定位或覆寫，取消不送出

#### Scenario: 已存全稿重試
- **WHEN** 全稿相同操作編號並行提交或回覆遺失後重試
- **THEN** 在相同環境、使用者、任務和修訂下只入隊一次，另一次有意識確認採新編號，舊修訂及缺失或不合法編號不入隊

#### Scenario: 補查與遲到回應
- **WHEN** 已切換任務或選取另一實例，上一任務才回覆，或首頁更新速度快於已選實例的補查
- **THEN** 保留目前選擇，補查同一筆不並行重發或因新陣列遭取消，驗證任務與實例身分

### Requirement: 選取單句的排程參數核對
系統 SHALL 分開處理展開與單次執行，保留來源、修訂、權限、篩選及寫入確認。

#### Scenario: 指定日期與凍結
- **WHEN** 選取含排程參數的 SQL
- **THEN** 明示業務時間、儲存的時區及展開後的真實單句，預覽不探測或入隊，確認只執行已核對的內容

#### Scenario: 失效與修正
- **WHEN** 來源、修訂、選區、時刻改變或有變數、方言、受限目標衝突
- **THEN** 原確認失效，說明對應原因且保留原稿，不能自動改庫、執行全稿或重送

#### Scenario: 合法跨庫
- **WHEN** 使用一般可跨庫來源，或同名表僅出現在別名、字串和註解
- **THEN** 不憑文字阻擋，仍需原單句驗證與資料源權限檢查

#### Scenario: 已核對的 Doris 唯讀查詢
- **WHEN** 有權讀取的操作者確認已綁定 Doris 離線來源的一條 SELECT
- **THEN** 只執行一次受限查詢並在開發頁顯示真實欄名、資料列、空值、截斷與耗時，不重送 Worker，不保存查詢結果，不使未授權者看到資料

### Requirement: 從錯配與空查詢恢復
系統 SHALL 以目前授權和已核對的來源建立未儲存副本，並支援按任務時區調整查詢日期。

#### Scenario: 明確另存至 Doris
- **WHEN** 核對指出方言或單庫不相容，且可確認唯一的目的資料庫
- **THEN** 只列可見且已映射的同庫 Doris 離線候選，唯一時預選，多個時須明選，沒有候選或撤權不得沿用。副本保留整份 SQL 且清除依賴，原稿不變，不儲存或執行

#### Scenario: 按業務日期再核對
- **WHEN** 使用者改選當地日期，或空結果後要求更改日期
- **THEN** 可核對 UTC 與任務日期，重新展開才允許明確查詢，原 SQL 和選區不變，失效或錯誤不可自動重送

#### Scenario: 少量結果
- **WHEN** 查詢成功且回傳少量資料
- **THEN** 手機與桌面優先顯示完整小結果，較長內容仍可捲動與返回編輯器

### Requirement: 同日開始與中斷安全核對
系統 SHALL 提供可明確操作的任務日開始，並對 Hive 中斷顯示分層核對提示。

#### Scenario: 保留時分與同日重設
- **WHEN** 已顯示目標日期但時刻不是當地日開始
- **THEN** 可見當地時刻和 UTC 日期差，只有明確操作才更改時刻，重新展開前禁止確認，不存在日期不得套用到下一日

#### Scenario: Hive 中斷後查看與重試
- **WHEN** 執行快照為 Hive SQL 且被取消或逾時
- **THEN** 實例詳情及對應重跑確認指引核對操作、執行資源與先前寫入。無日誌權限也能看到風險，不自動重送，不將一般成功或其他引擎當作 Hive 中斷

#### Scenario: 從 Hive 中斷實例開啟一般補算
- **WHEN** 實例已收到操作取消回報，值班人員從該實例開啟補數據
- **THEN** 清單及詳情應在操作入口前說明底層計算可能仍在繼續。同任務補算預覽及最終核對保留原實例、資源重疊及既有寫入風險，不將一般補算改為指定實例重跑。改選其他任務時不得沿用原實例警告

### Requirement: 助手套入與執行範圍一致
系統 SHALL 在套入選區後僅選取替換文字，保留前後原稿並可單步復原。過期選區不得回退為整稿套入。

#### Scenario: 選區前後含有其他語句
- **WHEN** 使用者只取代中間一段 SQL 並開啟執行核對
- **THEN** 核對範圍必須僅為替換內容，不自動儲存或送出，取消核對後可復原原文和選區

#### Scenario: 未儲存時切換環境
- **WHEN** 使用者取消捨棄或明確捨棄後切到另一個同名來源
- **THEN** 取消時保留原環境與編輯內容，明確捨棄後舊 SQL、選區與結果不得進入另一環境

#### Scenario: 同名來源已重新綁定
- **WHEN** 建議仍在畫面上而來源 ID、庫名相同，實體叢集識別已改變
- **THEN** 舊建議必須失效。僅修改顯示名稱不應使建議失效，切回原叢集也不能讓已失效建議復活

### Requirement: 唯讀查詢結果邊界
系統 SHALL 區分零列、失敗、剛好達到預覽上限、列數截斷和單值截短，讓長值與寬表可讀。

#### Scenario: 唯讀查詢結果邊界
- **WHEN** 使用者核對單次查詢結果並切換最大化、來源或任務
- **THEN** 僅依服務端訊號判別截斷，可鍵盤展開長值與還原面板，不重查或將結果帶至另一目的地

### Requirement: 過期發佈與草稿對照
系統 SHALL 拒絕過期保存及發佈，保留原視窗的 SQL，顯示伺服器修訂並提供安全的下一步。

#### Scenario: 過期發佈與草稿對照
- **WHEN** 一個視窗打開發佈核對後，另一個視窗先保存新修訂
- **THEN** 舊請求遇到 STALE_REVISION 時僅重新讀取清單，標明發佈未完成，呈現版本差異與另存途徑，不得以新修訂自動重送

### Requirement: 補算重疊與取消核對
系統 SHALL 避免同環境、同任務、同業務時刻的未完成補算再次入隊，區分批次取消與實際執行停止。

#### Scenario: 補算重疊與取消核對
- **WHEN** 預覽後另一批次佔用了部分時刻，或待處理的任務仍在暫停或取消中
- **THEN** 重新核對已排與尚未物化的時刻，發現衝突時拒絕提交並保留修正入口。不得改寫完成狀態或將取消當作回滾

### Requirement: 實體 MySQL 補算併發驗證
系統 SHALL 在同時提交或取消尚未確認時避免同一補算時刻重複入隊，保留不同時刻與合法重試。

#### Scenario: 實體 MySQL 補算併發驗證
- **WHEN** 兩個交易讀完同一時刻的空白批次後同時提交，或一批仍在等候取消
- **THEN** 相同時刻最多建立一次，已完成時刻可刻意重跑。測試不得接入既有資料庫或真實調度

### Requirement: 辨識編輯器執行與已存全稿
系統 SHALL 在送出前標明本次使用的選取內容、編輯器中的單句或已保存的整份草稿，顯示資料源、修訂用途和寫入風險。

#### Scenario: 辨識編輯器執行與已存全稿
- **WHEN** 使用者在已保存 SQL 上修改、選取或切換到整份草稿試跑
- **THEN** 確認頁應呈現準確腳本與目標。取消或遭拒不得保存或改寫草稿，未存內容不得暗中改為全稿試跑

### Requirement: 排程時區與實例時刻核對
系統 SHALL 區分業務時間、建立時間及最新嘗試的派發與結束時刻，明確標示時區和當時的 UTC 偏移量。

#### Scenario: 排程時區與實例時刻核對
- **WHEN** 同一時區秋季回撥及春季跳時，或台北業務日比 UTC 多一天
- **THEN** 以各時刻的有效偏移量分辨當地時間。未派發不顯示虛構的嘗試，不把派發時刻稱作引擎開始時間

### Requirement: 等待重試與節點診斷
系統 SHALL 在運維總覽定位待重試實例，區分首次嘗試、已重試次數與執行版本的上限，提示失聯風險並提供唯讀核對。

#### Scenario: 等待重試與節點診斷
- **WHEN** 實例正在等待重試、排隊、等待上游、取消中、失聯或失敗，並遇到節點回報過期或讀取失敗
- **THEN** 可查核版本及節點回報，保留當前實例且不重送。無法核對的上限不以草稿代替。重試中不提供當前實例的手動重跑

### Requirement: 區分執行拒絕、狀態未知與讀取失敗
系統 SHALL 分開呈現已存全稿遭拒、結果未知與讀取錯誤，操作警示只屬於當前任務，狀態重讀不可提交執行。

#### Scenario: 區分執行拒絕、狀態未知與讀取失敗
- **WHEN** 已存全稿被拒或未獲確認，使用者改看另一任務或重新讀取狀態
- **THEN** 不展示其他任務的拒絕、不顯示任意錯誤原文，不因重新讀取而送出操作，未知結果仍需核對執行紀錄

### Requirement: 辨認排程異動計數與查詢結果
系統 SHALL 區分成功實例的異動計數與未提供的查詢列數，只在有欄位且未截斷的查詢結果集確實為空時顯示零列，截斷時不得推斷總筆數。

#### Scenario: 辨認排程異動計數與查詢結果
- **WHEN** 同一任務有成功且異動計數 0 的實例，以及沒有結果集、查詢空集合或截斷的編輯器預覽
- **THEN** 各自顯示適用的計數與核對方式，切換實例及嘗試不套用其他回應的列數，既有手動執行與權限要求不變

### Requirement: SQL 助手逐次核對送出範圍
系統 SHALL 在每次產生、修訂或重試前展示本次需求、方言、精確附件與接收服務，區分平台識別資訊與模型輸入，經本次明確確認才送出。

#### Scenario: SQL 助手逐次核對送出範圍
- **WHEN** 使用者從未存稿選取一段、修訂建議或清空後編輯新的需求
- **THEN** 可在送出前看見實際需求與 SQL 原文。取消核對不送出，確認只送所列範圍，不自動附上其他對話、欄位清單或樣本，不更動稿件或執行 SQL

### Requirement: 同分頁未存 SQL 的核對與復原
系統 SHALL 重新登入後僅向同一身分、環境及授權範圍復原仍可存取的草稿。任務與來源核對完成前不得以未載入的清單清除緩衝，也不得以延遲復原覆蓋剛輸入的內容。

#### Scenario: 同分頁未存 SQL 的核對與復原
- **WHEN** 使用者在兩個未存任務間切換，會話到期後重新登入，目錄延遲或失敗，關閉錯誤後重試
- **THEN** 仍可讀寫的草稿保留內容及原修訂，最新版本不同可比較。異身分、環境、撤權或主動登出不復原，不持久化 SQL 且不自動儲存或執行

### Requirement: 計算作業提交前核對來源與結果庫
系統 SHALL 在取得 Kafka 位移後和登記執行嘗試後、呼叫外部提交器前，確認環境有效，逐一核對來源、結果庫和 Flink 的識別、版本、配置與驗證狀態，不得跨網路持有長鎖。

#### Scenario: 快照期間結果庫停用或版本漂移
- **WHEN** 結果庫在取位移期間停用、換版或改綁叢集
- **THEN** 拒絕建立本次嘗試，不送出外部請求，提示重新檢查綁定。

#### Scenario: 登記嘗試時綁定改變
- **WHEN** 登記嘗試完成後，最後核對發現綁定已經不同
- **THEN** 嘗試標為失敗、收回本次臨時身分，保留啟動時的獨立檢查，不自行重送。

#### Scenario: 最後核對與服務首次讀取之間資料源變更
- **WHEN** 人員從設計或新建表單送出 createOnly，包含每個輸入、輸出的資料源 ID 與最後核對過的版本
- **THEN** 服務 SHALL 在擷取位移前，以當前環境中有權使用、可用且已核驗的實際綁定逐一核對 ID 與版本。缺項或格式錯誤拒絕，版本過期回報衝突，不新增作業、嘗試或提交。後續核對仍然有效。
- **AND** 前端 MUST 明示重新核對的步驟，不得只靠改名或再按一次提交就接受新版本。既有未指定 createOnly 且不帶版本的舊式呼叫保留相容性，帶任一版本集合即核對兩端。

#### Scenario: 預檢拒絕後循鍵盤移往重新核對
- **WHEN** 來源或結果庫已換版，錯誤訊息已獲焦點，使用者在下一次繪製前開始核對
- **THEN** 抽屜 MUST 保留使用者移動後的焦點，允許直接以 Enter 回到設計，仍禁止提交過期綁定。

#### Scenario: 直接新建作業後以鍵盤重新核對資產
- **WHEN** 資產版本遭拒後重新讀取目錄，使用者在下一次畫面繪製前聚焦可用的重查按鈕或來源選項
- **THEN** 抽屜 MUST 保留該焦點，Enter 只能作用於使用者所選的控制項。目錄讀取失敗仍禁止送出，成功後保留作業編碼與名稱，重新選取兩端且核對版本後才可再次送出。

### Requirement: 發佈前保留已核對的草稿
工作台 SHALL 區分載入伺服器版本與使用者修改，對需人工確認的血緣提供權限相符的指引，不得自行確認或覆寫歷史。

#### Scenario: 協作衝突後載入最新版
- **WHEN** 使用者比對後載入已核對的最新版，編輯器內容隨之改變
- **THEN** 保留該修訂的確認狀態且不提示空儲存。取消替換應保留本機編輯。

#### Scenario: 從歷史回復異文
- **WHEN** 使用者複製不同歷史稿或編輯腳本
- **THEN** 不繼承舊確認，已知需要人工核對時阻止發佈，核對並儲存後才重新提供發佈。無差異且完整解析的 SQL 仍按伺服器規則處理。

#### Scenario: 關閉歷史版本後立即繼續編輯
- **WHEN** 使用者在版本抽屜關閉後、下一次畫面更新前將焦點移回編輯器
- **THEN** 工作台 MUST 保持使用者所選的焦點。只有同一工作區失去焦點時才回到原入口。
- **AND** 有未儲存的輸入時，取消複製 SHALL 保留文字、未儲存狀態及版本抽屜。只有明確確認才能替換本地稿，且不能自動送出儲存。

### Requirement: Explain publication cycles without mutating the graph
The workspace SHALL distinguish the proposed links from the published upstream links on a publication cycle rejection and limit path disclosure to authorized visible tasks.

#### Scenario: A draft removal has not replaced a published edge
- **WHEN** a reverse dependency is rejected with a publication cycle
- **THEN** explain the unchanged published graph and the required review order, without editing dependencies or retrying the operation

### Requirement: 編輯器直連已映射 Doris 單句唯讀快跑與試跑三態對帳
開發工作台 SHALL 支援在不建立排程實例的前提下，以 `Ctrl+Enter` 或執行鍵對已映射 Doris 來源執行選取優先（無選取時取游標所在單句）的唯讀 `SELECT` 查詢，並為編輯器寫入試跑及任務試跑提供唯讀三態斷線對帳，且試跑成功絕不滿足正式排程上游依賴。

#### Scenario: 未存草稿或已存任務以快捷鍵執行單句 Doris 唯讀查詢
- **WHEN** 有權限的操作者在綁定已映射 Doris 離線資產的 SQL 編輯器選取單句（或置游標於單句內）並按 `Ctrl+Enter`
- **THEN** 系統 MUST 驗證相同任務與瀏覽讀取權限後直連唯讀查詢通道回傳最多 200 列結果，若目標包含寫入語句或多句混選則 MUST 阻擋且不自動派送 Worker

#### Scenario: 編輯器試跑與任務試跑斷線後唯讀三態對帳
- **WHEN** 客戶端於送出編輯器試跑或任務全稿試跑後遭遇回應遺失並呼叫對帳端點
- **THEN** 系統 MUST 唯讀回報 `ACCEPTED`、`NOT_ACCEPTED` 或節點離線之 `UNKNOWN` 而不自動重送，且 `version_no = 0` 之試跑成功實例 MUST NOT 被排程器視為滿足正式下游依賴

### Requirement: SQL 腳本助手受控快速 CLI 模型綁定與 Doris 查詢分層錯誤診斷
系統 SHALL 支援在 SQL 腳本助手選用受控本機 CLI 快速子模型並逐次校驗 `consent.modelName` 與附件雜湊，同時在數據瀏覽 Doris SQL 查詢中精確區分缺庫、語句逾時與過期遲到回應。

#### Scenario: SQL 腳本助手切換快速 CLI 子模型並核對同意綁定
- **WHEN** 使用者在 SQL 腳本助手選擇白名單內的本機 CLI 供應商與快速子模型送出生成請求
- **THEN** 後端 MUST 核對 `MAY_LEAVE` 同意中之供應商、`modelName` 與 `attachmentHash` 完全一致後方可呼叫無工具沙箱程序，不符時 MUST 回傳 `412` 零外呼，且生成之 SQL MUST NOT 自動執行

#### Scenario: Doris 缺庫、查詢逾時與切換後遲到回應隔離
- **WHEN** Doris 數據瀏覽查詢遇到目標資料庫不存在、執行超過語句時限、或使用者切庫／重送後舊查詢遲到返回 `200`
- **THEN** 後端 MUST 分別回傳 `400 DORIS_DATABASE_NOT_FOUND` 與 `408 DORIS_QUERY_TIMEOUT`（附明確時限診斷），且前端請求世代柵欄 MUST 丟棄遲到的舊回應以防串改當前結果

### Requirement: 多叢集有界並行探測、資料源在用保護清單與跨段日誌檢索
運維與資產介面 SHALL 以有界並行機制隔離單一慢叢集探測延遲，在停用或刪除仍被引用之資料源時列出受影響消費者，並在作業日誌檢視中支援嘗試歸屬標記與跨段中日文長行搜尋。

#### Scenario: 刪除或停用仍被作業或特徵引用的資料源
- **WHEN** 管理員嘗試停用或刪除仍被計算作業、離線任務或線上特徵引用的資料源
- **THEN** 系統 MUST 以 `409 DATASOURCE_IN_USE` 拒絕並回傳受影響的消費者識別清單，同時多叢集健康探測不因單一逾時實例阻塞整頁回應，作業日誌檢索可定位跨分段長行並標示所屬 `ATTEMPT`
