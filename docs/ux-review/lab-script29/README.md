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

## 第 36 輪 · 同時執行與容量釋放

相同環境與映像執行 `python -Bu docs/ux-review/lab-script29/check_concurrent.py`。此腳本共用 [回環 Worker 測試元件](check_dispatch.py)，只在該程序將容量設為 2。先同時提交兩個 Python 容器，飽和時提交第三筆，再取消第一筆、重送剛才的第三筆，最後並行三組正常與非零退出。每一組結束時核實容器清空。所有預期狀態都由程式斷言。

| 指標 | 第一批 | 第二批 |
|---|---|---|
| 另送一筆新 ID | 429 WORKER_BUSY | 429 WORKER_BUSY |
| 已受理 ID 重送 | RUNNING | RUNNING |
| 任務輸出就緒後，取消到 KILLED | 4.46 秒 | 3.11 秒 |
| 另一個執行中任務與被拒後重試 | 均成功 | 均成功 |
| 3 組並行成功及非零退出 | 3 SUCCESS，3 FAILED | 3 SUCCESS，3 FAILED |
| 每批唯一任務、LOST、容器殘留 | 9、0、0 | 9、0、0 |

每筆輸出均與預期相符。兩批之間另重跑原來五個單槽案例，結果均符合預期，手動取消 5.51 秒。並行僅使用兩個槽，最慢一對各用時 15.96 與 15.79 秒。未在同等極端主機負載下證明失聯現象已消失。
