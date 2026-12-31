# R155 · 環境與授權變動

獨立基線 `0686ff95757e912903006d0828365f02424f5419`。本輪測試限定合成 H2 及靜態回環站，沒有連接平台、外部作業或現場資料。原 F 組的失敗案例以相同的 HTTP 操作重建，未改其腳本。

|案例|修改前|修正與實測|
|---|---|---|
|F64-1 管理員同時設定預設|兩位管理員各選不同的環境，帶版提交 8 輪。3 輪清除舊預設時拋出 ObjectOptimisticLockingFailureException，輸家收到 500。|只在環境控制器處理樂觀鎖衝突。8 輪皆有成功，5 輪另一方收到 409 OPTIMISTIC_LOCK_CONFLICT，3 輪串行完成。各輪恰好一個啟用預設。|
|F64-2 離線任務|獨立 QA 證實發布後取消補算再刪環境產生 1 筆孤立任務。|重建非預設環境、合成 Python 空操作草稿、發布 v1、閏日預覽、批次確認及取消。刪環境回 409，孤立數 0，版本仍在。全程關閉調度。|
|F64-3 角色|獨立 QA 證實只剩角色分派也能刪除環境。|ALL 與特定環境角色並存。刪除回 409，環境與綁定各保留 1 筆。經角色 API 移除特定範圍，保留 ALL 後才可刪除。|
|正反對照|原版阻擋叢集引用。|叢集在用仍回 409，無引用可停用及刪除，再讀 404。唯一預設不可停用。|
|F61-1 一般重新登入|兩個視窗在角色、密碼、停用各次變動後，6 次下一次請求全部 401 UNAUTHORIZED。|維持原通用重新登入提示及原狀態碼。未增加可識別帳號狀態的訊息，未修改授權失效策略。|
|四語 Edge|首次測試路由未涵蓋子路徑，靜態站拒絕寫入。修正攔截規則後重跑。|375 觸控與 1366 桌面，四語共 8 組。鍵盤送出遇衝突後保留名稱、舊表單禁止再送、重讀環境、Esc 關閉可查看新版本。在用刪除有操作指引。401 顯示原有通用提示。未攔截的實際寫入為 0。|

[窄屏](conflict-375.png) · [桌面](conflict-1366.png) · [測試摘要](results.txt)

刪除先鎖環境列再檢查成員，與離線儲存及角色指派共用鎖。舊最小測試架構容許缺表，其他查詢失敗必須中止。未實測實體 MySQL 鎖競爭、全部種類資產新增與刪除並發或歷史孤兒修復。衝突輪數受交易排程影響，測試只允許成功或明確的版本衝突，且每輪至少一次成功。

## 重跑

- JDK 17，回環隨機埠，獨立 H2、停用調度。 `mvn -o -pl platform-server -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='PlatformSecurityRbacAndWorkloadIntegrationTest#concurrentDefaultChangesRemainRecoverable+epochInvalidationIsGeneric+protectEnvironmentRoleBinding+protectPublishedEnvironment+staleConcurrentRoleUpdateIsRejectedAtomically+unmappedEnvironmentConflictAndPartialBindingAreDenied+scopedRolesAndRevocationApplyOnNextRequest+replacingAllRolesCannotLockOutAdministrator+everyBrowserBusinessEndpointHasRegisteredApiPermission' test`，9/9。紅測於等價的 MockMvc 隔離副本運行，未保留重複測試類。
- 在 platform-ui 使用已安裝的離線依賴，依序執行 `node node_modules/typescript/bin/tsc --noEmit`、`node node_modules/vite/bin/vite.js build`、`node tests/environment-r155.browser.mjs`。Vite 提示主檔 522.52 kB。MockMvc 回環 57491、Edge 54487 與 50778 均已確認停止。
- `openspec validate configurable-multi-env-deployment --strict --no-interactive` 通過。


完整 PlatformSecurityRbacAndWorkloadIntegrationTest 首跑 27/28，其他測試已合法建立 qa 環境，導致本測試的單環境前置檢查失敗。保留原斷言，併發測試改從獨立 Spring 測試上下文和新 H2 庫開始。一次重跑於編譯時中斷，最終使用相同指令改以整類名稱執行 28/28，無跳過。61735、53968、59249 皆已確認不再監聽。另以 git apply --check 核對 R163 補丁可套用，本輪未合併。
