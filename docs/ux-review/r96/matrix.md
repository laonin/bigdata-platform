# R96 · Carbon 22 返回設計與切換來源

基線為本工作樹 R92 提交 2d71594。先關站，以原樣 R92 建置重啟復現。修改後重建、重啟，最後再重啟同一建置跑 R92 的部署核對。均為 127.0.0.1:18183，啟用前獨佔檢查，完成後關閉。測試只用臨時瀏覽器內的 IndexedDB 和合成 GET，無 POST。詳見 [基線](evidence/before.json)、[修正後](evidence/after.json)、[R92 回歸](regression/after.json)。

## 觀察與驗收

|項目|R92 基線|R96|
|---|---|---|
|觀測與瀏覽器返回|已能保留 Alpha WIP、基準 r2、來源 71、目標 72、未存映射 region|保留原機制。觀測返回和瀏覽器返回均複驗|
|部署抽屜返回|內部沒有直接返回設計按鈕|可直接返回原設計。已編輯的作業表單保留在原範圍，從觀測頁重開確認名稱 Job WIP 與 Flink 13。僅自動帶入且未編輯的表單用直接返回時不佔用新草稿|
|切換 #71 → #73|無提示，立即清空原映射|預覽受影響欄位，其中 user_id 在新來源不存在。取消完整保留原稿。確認後即使欄位同名也須重新選取，保留目標 72，重新驗證可用欄位。未選時封鎖保存，選取 batch 後可保存|
|已改編 Beta WIP 再從 Alpha 作業返回|未測|先提示現有未存內容。取消保留 Beta WIP，第二次確認還原 Alpha WIP、原 r2 與 region，沒有自動保存任何一份|
|其他分頁已保存 r3|未測|模擬 IndexedDB 交易改版且無廣播。返回保留原 r2 並提示 r2 → r3，禁止直接覆寫|
|取消及確認環境切換|未測|取消仍有 Alpha WIP。確認進入無啟動權限的 b 後，設計名、兩端點與清單均空，無準備按鈕|

## 畫面

|尺寸|部署抽屜|返回|來源切換|重驗|跨稿及隔離|
|---|---|---|---|---|---|
|1366|[前](evidence/before-1366-deployment.png) / [後](evidence/after-1366-deployment.png)|[前](evidence/before-1366-return.png) / [後](evidence/after-1366-return.png)|[前](evidence/before-1366-switch.png) / [後](evidence/after-1366-switch.png)|[影響](evidence/after-1366-impact.png) / [重選](evidence/after-1366-mapped.png)|[保護](evidence/after-1366-guard.png) / [舊版](evidence/after-1366-stale.png) / [環境 b](evidence/after-1366-isolation.png)|
|375|[前](evidence/before-375-deployment.png) / [後](evidence/after-375-deployment.png)|[前](evidence/before-375-return.png) / [後](evidence/after-375-return.png)|[前](evidence/before-375-switch.png) / [後](evidence/after-375-switch.png)|[影響](evidence/after-375-impact.png) / [重選](evidence/after-375-mapped.png)|[保護](evidence/after-375-guard.png) / [舊版](evidence/after-375-stale.png) / [環境 b](evidence/after-375-isolation.png)|

## 重跑

執行 [獨立劇本](browser.mjs)，共用 [R92 回環站](../r92/lab.mjs) 和離線建置器。[前置條件](../r92/matrix.md) 相同。重跑覆寫 R96 同名證據，回歸結果另存 regression，不會寫回 R92。

```powershell
pwsh -NoProfile -File docs/ux-review/r96/run.ps1 -Phase before -Revision 2d71594
pwsh -NoProfile -File docs/ux-review/r96/run.ps1 -Phase after -Revision HEAD
openspec validate track-platform-quality-acceptance --strict
```

實測 tsc、Vite build、9 項 access、6 項合約、8 項整合設計與設計庫測試。Vite 有超過 500 kB 的分塊提示。Chrome 159 離線測繁中 1366×768 滑鼠與 375×812 觸控模擬，未驗實機、其他瀏覽器與四語畫面。

未存稿只在同分頁相同授權範圍保留，切換環境需確認。未提供跨登入、重新載入或瀏覽器崩潰的草稿恢復。未測真實多使用者、Flink、Worker 或網路，未執行實際作業。
