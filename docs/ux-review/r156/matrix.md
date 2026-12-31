# R156 · #77 HBase 舊版本延遲送達

## 問題與變動

E 組在 0686ff9 用兩個 HBaseFeatureSink 重現 v1/15 延後寫入，已確認的 v2/90 實體列退回 v1/15。LiveFeatureStorageAccessor 正確依 v2 柵欄拒讀，導致線上特徵消失。修正只在 Flink HBase 輸出層，沿用 BaselineNamespace 和既有 feature_version 十進位字串。無 schema 變更，未放寬讀取與基線邏輯。

- 寫前對列與特徵版本柵欄作數值比較。較舊更新略過，未出現的列要求欄位不存在，已有列要求觀測的版本位元組完全相等。版本改變則重新讀取，最多四次，耗盡保留尾端並拋出寫入失敗。
- 同一版本允許正常更新，updated_at 只是各節點牆鐘。列與柵欄跨列沒有單一交易，成功後再核對柵欄。若已被新版清空，在該列仍屬舊版時才條件清理至觀測時間戳，讀取端繼續執行版本隔離。
- 每次有確定結果才移出緩衝。未確認或中斷後的尾端再次核版本，撤權仍直接捨棄緩衝。未引入自動外部重派。

## 自動測試

JDK 17 兩核心，離線執行 `mvn -o -pl platform-data-explorer,platform-feature-center,flink-dynamic-runtime -am -Dtest=HBaseFeatureFenceTest,RuntimeContractTest -Dsurefire.failIfNoSpecifiedTests=false test`。上述模組編譯產物供下方合成站使用。原版先跑 7 案全失敗，修後 9/9 與既有 RuntimeContractTest 8/8 通過，無略過。

| 模擬 HBase 原子列條件 | 實測結果 |
| --- | --- |
| v1/15 晚於 v2/90，v9 晚於 v10 | 保留較高版，兩個版本欄及金額一致 |
| 執行緒停在 mutation 前，另一個 Sink 先送 v2 | 已有列及原本不存在的列都守住 v2 |
| 插入期間進入新版空發布 | 移除本次舊版，下一筆舊版不再插入 |
| 已確認首筆後第二筆中斷，首筆同版已更新、第二筆升級 | 再試未重放首筆，第二筆略過，尾筆落地 |
| 回應遺失後新版寫入、連續 CAS 競爭 | 舊版不覆寫新版，四次失敗即停，解除競爭再試可完成 |
| 非數字版本、保留鍵、緊急撤銷 | 拒絕覆寫或清除緩衝，無額外寫入 |

## 真實 HBase 複驗

採用 E 組測試流程及專案 [R44 / R47](../lab-hbase44/README.md) 的依賴與獨立站，在工作樹根目錄以 WSL Ubuntu 24.04 非 root 執行 `env -i PATH=/usr/bin:/bin LANG=C.UTF-8 HOME=/home/qilin bash docs/ux-review/r156/lab.sh`。保留 LF 行尾，需支援 unshare 的本機環境及上述已編譯 class。使用兩核心、低優先級、私有 PID/mount/network、暫存 tmpfs、無外部路由與獨立 ZooKeeper。只啟本次服務與客戶端，無完整 Flink 作業。

[實測節錄](physical.txt) 記錄 HBase 3.0.1 與 shaded client 2.6.2。實體基線 v1 → v2 → v1 回 409，舊 Sink v1/15 延遲 flush 後，原生讀列與線上讀值均維持 v2/90。同一版本再更新至 83 成功；先送 v3/35 再送 v2/77，保留 v3/35。測試未靠時鐘延後表示寫入已成功，均讀回核對。實驗附帶的 23 項 HBase 測試通過。

私有網路 34400、34420、34481，關閉後零監聽，client 與 server 均退出 0。停機時 ProcedureExecutor 曾輸出 PEWorkerGroup 尚有活動執行緒，之後程序正常退出。峰值 RSS 抽樣 511404 KiB，leases=0，合成表、namespace 及暫掛目錄已回收。

限制：單機 SIMPLE 模式、合成連線與資料。未驗 Kerberos、多節點、正式 ACL、吞吐壓力、完整作業切換、端到端 exactly-once。每筆增加讀取及條件操作；目標族需支援讀與條件寫入。HBase 跨列無原子交易，若在寫入後核對前斷線，仍依賴讀端柵欄過濾。此修正保護版本單調性，不承諾同版多寫入者的事件順序或修復過去已遭覆蓋的資料。
