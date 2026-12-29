# 從單一角色升級至環境授權

配合[部署程序](offline-scheduler-deployment.md)與[權限矩陣](rbac-permission-matrix.md)使用。先在獨立庫演練，正式切換需經變更核准並安排維護窗口。

## 切換前

1. 備份元數據庫、Flyway 歷史、加密金鑰版本及相同版本製品。還原至另一空庫，核對帳戶數、角色分布、索引和版本。保留原庫，避免把恢復操作指向線上庫。
2. 確認歷史版本為 V4 且校驗通過，環境有唯一有效預設值。查明未知舊角色，確認至少一位 ACTIVE 的 ADMIN 可正常登入。非空舊庫若欠缺管理員，須先按舊系統的帳戶恢復流程處理。
3. 凍結舊版寫入，停止舊控制面。先部署相容 Worker，接著用單個新節點自動遷移，保持調度和 Shell 關閉。不要讓新舊節點混用授權模式。

## 遷移範圍

V5 新增 bdp_rbac_meta、bdp_role、bdp_permission、bdp_role_permission、bdp_user_role。保存舊帳戶 ID、雜湊、狀態與舊角色。舊 ADMIN 映射為 SUPER_ADMIN，OPERATOR 映射為 PLATFORM_OPS，VIEWER 映射為 VIEWER，範圍均為 ALL。停用帳戶保留映射但不參與有效授權。未知角色不自動提權。新角色 ANALYST 和 DATA_DEVELOPER 需明確指派。

V6 新增調度資料結構與租約列，詳見[架構](offline-scheduler-architecture.md)。兩版遷移均由 Flyway 管理。MySQL DDL 可能隱式提交，失敗時保留現場，逐項比對結構及歷史，禁止直接重跑半套 DDL 或手改校驗值。

初次遷移後，尚未開放管理寫入前核對下列查詢。第一組每個合法舊角色都應只有對應的 ALL 映射，第二組應至少一人，最後一組應為零。

```sql
SELECT u.role, u.status, b.env_scope, b.role_code, COUNT(*) AS n
FROM bdp_user u LEFT JOIN bdp_user_role b ON b.user_id = u.id
GROUP BY u.role, u.status, b.env_scope, b.role_code;

SELECT COUNT(DISTINCT u.id) AS active_owners
FROM bdp_user u JOIN bdp_user_role b ON u.id = b.user_id
JOIN bdp_role r ON r.code = b.role_code
JOIN bdp_role_permission rp ON rp.role_code = r.code
JOIN bdp_permission p ON p.code = rp.permission_code
WHERE u.status = 'ACTIVE' AND b.env_scope = 'ALL' AND r.code = 'SUPER_ADMIN'
  AND r.enabled AND p.enabled AND p.code = 'admin:rbac:manage';

SELECT COUNT(*) AS unexpected
FROM bdp_role_permission
WHERE role_code IN ('VIEWER', 'PLATFORM_OPS')
  AND (permission_code LIKE 'scheduler:%' OR permission_code = 'admin:rbac:manage');
```

## 驗收及後續管理

- 輪替舊 Session，用合成帳戶測試讀取、禁止操作、跨環境繫結與撤權。舊欄位 bdp_user.role 僅為相容身份。改動舊角色會把該帳戶全部指派替換為新的單一 ALL 映射，日常細分請從「角色與權限」操作。改動密碼、狀態或舊角色會使既有會話失效。
- 修改角色或用戶繫結前保存矩陣快照。兩個管理員基於同一版本提交，只有第一筆成功，第二筆重新讀取。移除最後超管或自己的最後管理權必須整筆回滾，並能查到拒絕或失敗事件。定期複核多環境權限與停用帳戶。
- 通過單節點驗收後逐台啟用同版副本。從主庫讀政策，不要把該查詢導向延遲副本。禁止把治理權交給僅負責個別環境的帳戶。

## 恢復

僅權限誤配時，先用仍可治理的全域超管按差異恢復，不回退整個資料庫。必須退版時先凍結授權、發佈與補算，排空或逐項核對 Worker，保存增量變更與外部寫入紀錄。用升級前一致備份恢復至新的隔離庫，驗證 V4、帳戶與舊製品相容性。逐一審核新版撤權在舊版是否失效，必要時先限制帳戶。核准切換後再恢復流量，保留新版庫供對帳。

本次在隨機 MySQL Schema 以 Flyway 遷移至 V4，植入合成 ADMIN，使用 mysqldump 的單交易模式在記憶體備份。升級兩版並完成 validate，另建空庫還原，核對 V4 和原帳戶角色，再驗證能重新套用兩版。兩個臨時庫均已清理。此演練涵蓋結構及合成帳戶，正式資料增量對帳和實際切流仍需在目標部署驗證。
