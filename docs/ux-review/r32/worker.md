# 9.4 授權集群實測分層

2026-12-30。本項保持開放。此處分清開發測試、獨立實機測試和完整控制面分派。獨立實驗目錄由複驗者維護。

|範圍|證據與結果|尚未證明|
|---|---|---|
|MySQL|Windows 執行完整 unittest，專用新資料目錄與隨機回環埠，測試 Worker 探測、實際執行與身分漂移拒絕。原隔離站另有兩筆真實試跑。|不代表其他方言|
|Doris|獨立 lab-olap29 的隔離 FE/BE，TLS 回讀兩列、合計 29，受限帳號探測及 SELECT 成功，錯誤集群識別拒絕。|完整平台分派|
|StarRocks|獨立 lab-olap29 的隔離 FE/BE，TLS 讀回同值。僅有 SELECT 的帳號直接查詢成功，SHOW FRONTENDS 回 5203。必須拒絕。|符合最小權限的物理身分驗證及完整分派，未授予額外權限|
|Hive SQL|獨立 lab-hs29 使用 Spark Thrift Server 實作的 HS2 協議，TLS 成功兩列，錯誤 CA 或主機名拒絕。原版 Thrift 空句柄清理掩蓋了錯誤分類。|獨立 HiveServer2、Kerberos、LDAP 與完整平台分派|
|腳本|獨立 lab-script29 在無 systemd 環境觀測不到配額。獨立 systemd 環境觀測 CPU 100000/100000、記憶體 536870912、swap 0、PID 32。舊版取消與引擎均在十秒到期。|正式環境未啟用 Shell，未更動真實 Worker 或控制面權限|

開發回歸在容器內核對 cgroup v2 後才載入腳本。根據 [Podman 移除參數](https://docs.podman.io/en/latest/markdown/podman-rm.1.html) 與 [存在性檢查](https://docs.podman.io/en/latest/markdown/podman-container-exists.1.html)，單容器停止寬限 1 秒，命令上限 12 秒，另以 4 秒核對，最多兩次。只有確認不存在才視為已清理。拒絕權限、連線問題與清理失敗均不得假報成功。
