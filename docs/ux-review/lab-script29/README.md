# 腳本執行與取消的隔離複驗

2026-12-30，Worker 修訂 `e484755`。使用獨立 Linux 帳戶、rootless Podman 4.9.3 和合成資料。測試中的 Shell 開關只作用於測試程序。未修改 18080 所連的既有 Worker。所有憑證均為臨時產生。沒有掛載業務資料或使用業務憑證。

## 複驗環境

專用 WSL2 發行版 BDP-QA-29 使用 Ubuntu 24.04.5 官方 amd64 映像，下載後與該版 SHA256SUMS 核對。摘要為 `bb415d824822c4b878125729af451a5d18fb13d1cf5cbed9a7393ad64ac6039e`。建立參考 [WSL 匯入](https://learn.microsoft.com/en-us/windows/wsl/use-custom-distro) 和 [systemd 支援](https://learn.microsoft.com/en-us/windows/wsl/systemd)。需要 cgroup v2 委派與使用者 systemd 匯流排、podman、uidmap、slirp4netns、fuse-overlayfs、python3-venv，另有預拉取的 Python 3.12 Alpine 映像。用未提權的專用帳戶執行。請勿與其他工作共用該帳戶或並行兩個測試，最後會確認沒有任何 bdp-offline 容器。

在倉庫根目錄執行。已有環境時可直接使用對應的 Python 虛擬環境。

```bash
python3 -m venv ~/bdp-lab-script29/env
source ~/bdp-lab-script29/env/bin/activate
python -m pip install -r offline-backfill-runner/requirements-offline.txt
export BDP_OFFLINE_SCRIPT_IMAGE=docker.io/library/python@sha256:3ed2b2d6f92e4b4fce1ae0ea0e6759f05799626387ec288962e947565ab7d3dc
podman pull "$BDP_OFFLINE_SCRIPT_IMAGE"
python -B docs/ux-review/lab-script29/verify_worker.py
python -B docs/ux-review/lab-script29/check_dispatch.py
```

## 結果

- 原有 Ubuntu 環境未啟用 systemd。舊版可以啟動腳本，但容器內看不到實際的 CPU、記憶體、交換和 PID 配額。修正後在該環境單獨執行 `verify_worker.py --expect-unsupported`，Python、Shell 都在第一個輸出前被拒絕，分類為 ISOLATION_LIMITS_UNVERIFIED。
- 專用環境中 Python 容器僅有 lo，UID/GID 均為 65532，唯讀根目錄，工作目錄 /work。實測 memory.max 536870912、memory.swap.max 0、pids.max 32、cpu.max 100000 100000。Shell 回傳 QA_42。
- 舊版手動取消時清理與引擎寬限均在十秒到期，經 Worker 回報 LOST。修正參考 [Podman 移除參數](https://docs.podman.io/en/latest/markdown/podman-rm.1.html)。修正後直接執行器五項符合預期，並逐項核對容器已不存在。
- [Worker 驗證](check_dispatch.py) 使用回環連線與雙向 TLS、簽名、心跳、提交、狀態、取消。一次主機重負載併跑時，非零退出測例的清理未能及時確認，回報 LOST。另一次無配額環境也曾遇到清理無法確認。事後各自查無殘留。這是可用性風險。
- 分開重跑後，Python、Shell、非零退出、超時及手動取消分別得到 SUCCESS、SUCCESS、FAILED、TIMEOUT、KILLED，耗時約 7.22、6.36、6.58、7.00、7.30 秒。相同 ID 再次提交保留終態，容器殘留為零。單機耗時含建立與清理，不能用來估算生產吞吐量。
- 上述覆蓋 Worker 介面至容器，未經 Java 平台排程、多人授權、正式資源池及提權流程。完整跨系統驗收仍待補足。
