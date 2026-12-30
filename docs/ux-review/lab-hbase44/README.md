# HBase 資料瀏覽實機驗收 · R44 / R47

[R44 原始記錄](R44.md) 保留修復前六項差異與當時的雜湊。現行腳本對應 [R47 修復複驗](R47.md)，另見 [前端游標協議](contract.md)。試驗使用 WSL Ubuntu 24.04、新的單機 HBase 3.0.1 和平台指定的 shaded client 2.6.2，沒有連線其他服務。

## 重現

在 WSL 的一般使用者 `qilin` 下執行，保留 LF 行尾。需要本機 Java 17、Python 3、util-linux、iproute2、可用的 CPU 2 和 3、可建立使用者命名空間及約 2.7 GiB 可用記憶體。

```bash
cd /mnt/c/Users/qilin/.gemini/antigravity/scratch/bigdata-platform-offline-rbac/docs/ux-review/lab-hbase44
# 只編譯並執行 3 個 JUnit 測試類別
env -i PATH=/usr/bin:/bin LANG=C.UTF-8 HOME=/home/qilin bash run.sh --unit
# 包含上述單元測試、實機資料與 MockMvc
env -i PATH=/usr/bin:/bin LANG=C.UTF-8 HOME=/home/qilin bash run.sh
```

[run.sh](run.sh) 逐項列出本機依賴。使用現成的 `/home/qilin/bigdata/hbase-3.0.1/lib` 與 `/mnt/d/service/maven/repo`。另需工作樹已有的 platform-cluster、platform-common、platform-datasource、platform-data-explorer 的 target/classes。只複製指定註冊類、環境型別及 Controller 依賴的 class 至臨時目錄，不載入專案配置或現有 HBase conf。直接用 javac 編譯 16 個產品來源檔、3 個測試類別、[Unit47.java](Unit47.java) 和 [Explorer44.java](Explorer44.java)，不使用 Maven 或寫入專案 target。啟動前及結束後核對雜湊。若型別或 jar 缺失，應以失敗退出。

- 正常退出 0 表示基準及所有比對均成功。若看到 `completed with semantic differences` 且退出 2，代表基準、客戶端及伺服器關閉檢查已通過，但有 `DIFF`。其他非零退出或沒有完成標記須另查啟動、依賴、斷言或清理問題。
- 每次使用 `mktemp` 新建私有路徑，將它設為 HOME、JVM 暫存、資料和日誌目錄。私有 PID、掛載與網路命名空間只啟用 lo，沒有預設路由。檢查 UID、有效能力及 127.0.0.1 上的 34400、34420、34481 三個監聽埠。HMaster 本機模式同 JVM 執行 RegionServer 和 MiniZooKeeper。客戶端使用另一 JVM。兩端使用新造的本機 SIMPLE 身份。
- 限制為 nice 15、兩核心、javac 堆 224 MiB、Server 堆 896 MiB、Client 堆 288 MiB、服務及客戶端 2,700,000 KiB RSS 抽樣守衛、整體 195 秒逾時。RSS 是抽樣，沒有設定系統或 cgroup 上限。
- 以測試子類提供合成的環境 44 和固定目標，覆寫 `ExplorerClusterRegistry.resolveHBase`。資料讀取走產品 `HBaseExplorerService` 或 `HBaseSqlTranslator → HBaseSqlExecutor`，共用真正的 `ExplorerClientCache → HBaseConfigurationFactory.executeWithLease`。直接 HBase 客戶端負責建表、種資料、核對兩版本、回收及停止本輪獨立實例。
- Spring MockMvc 在 JVM 內檢查參數與回應，使用合成環境解析器，沒有啟動 HTTP 服務。未涵蓋實際註冊資料庫、瀏覽器、RBAC、Kerberos、TLS、多節點或正式環境容量。只驗證一般合成業務讀取，不代表整體平台驗收通過。
