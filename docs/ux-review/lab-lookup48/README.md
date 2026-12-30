# R48 · 合成 HBase 匯率與特徵解算

[實測與限制](R48.md) · [匯率試驗](Lookup48.java) · [基線單一案例](Fence48.java) · [隔離啟動器](run.sh)

在 WSL Ubuntu 24.04 以一般使用者 `qilin` 依序執行。兩條命令各自編譯、啟動全新 HBase、回收資料後才返回。無須 Maven 或額外下載。

```bash
set -e
cd /mnt/c/Users/qilin/.gemini/antigravity/scratch/bigdata-platform-offline-rbac/docs/ux-review/lab-lookup48
env -i PATH=/usr/bin:/bin LANG=C.UTF-8 HOME=/home/qilin bash run.sh
env -i PATH=/usr/bin:/bin LANG=C.UTF-8 HOME=/home/qilin bash run.sh --fence
```

- 需要 Bash、util-linux、iproute2、Python 3、OpenJDK 17、允許一般使用者建立命名空間、可用的 CPU 2 和 3、約 2.7 GiB 可用記憶體。只編譯匯率試驗可用 `bash run.sh --compile`。保留 LF 行尾。
- 依賴本機 `/home/qilin/bigdata/hbase-3.0.1/lib` 與 `/mnt/d/service/maven/repo`。腳本從工作樹的 platform-cluster 和 platform-datasource 的 target/classes 讀取必要的類別簽名。基線測試另外透過私有符號連結供 Mockito 載入 platform-common、platform-cluster 和 platform-datasource 的類別。只在新建的臨時目錄編譯，未載入既有 HBase 配置。依賴清單和版本見腳本。
- 使用 `mktemp`、獨立 PID、掛載及網路命名空間。僅有回環介面、無預設路由、無有效能力。HBase Master、RegionServer、MiniZooKeeper 在同一個獨立 JVM。僅監聽 127.0.0.1 的 34800、34820 與 34881。基線案例原始碼固定使用 2181 與 /hbase，因此第二次另建命名空間，把該次私有 MiniZooKeeper 設為 2181，無法連到宿主機現有服務。
- 固定兩核心、nice 15，javac 堆上限 224 MiB，Server 896 MiB，Client 384 MiB。服務期間每次抽樣 RSS 高於 2,700,000 KiB 即終止，非 cgroup 硬上限。每次總逾時 195 秒。各輪以 SHA-256 檢查已列入清單的來源與主要執行檔。請勿直接在宿主機啟動測試類別。
- 匯率試驗不連任何 Kafka、Doris、Flink 叢集或主站。事件、手動需求、資料源和基線皆為程式內建立的合成資料。僅對本輪空白 HBase 寫入維表。基線案例另建自己的臨時使用者表，JUnit 僅選取 `BaselineFenceLiveTest#hbaseRowCasFence`，未選取 Doris 測試。
