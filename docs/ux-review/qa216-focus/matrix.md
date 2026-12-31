# QA216　執行明細鍵盤焦點

Edge 桌面在第二次打開 #1946 明細時，以 MutationObserver 在入口出現後立即聚焦補算，經過掛載的動畫幀後直接按鍵盤 Enter。未新增延時或放寬 timeout。

| 情境 | 觀察 |
|---|---|
| 原版 64529 | 繁中 1366 重現。補算先取得焦點，下一幀移到右上展開按鈕。按鍵會作用在其他控件。 |
| 修改後 51024 | 初次聚焦尊重對話框內的焦點、最上層對話框及可見元素。繁簡英日 1366 皆留在補算，Enter 進入正確步驟。375 觸控四語皆過。保留首次直接操作補算、警告、換任務及無誤送檢查，合計 16 次合成預覽。 |
| 關聯回歸 53104 | 血緣歷史 15 組通過，含取消、明確覆蓋、同步及關閉後立即鍵入。 |

兩站皆為攔截式 API，無真實排程、寫入或引擎任務。各站關閉且無意外寫入與瀏覽器例外。共用對話框焦點調整尚未逐一走查平台所有對話框。

```powershell
Set-Location platform-ui
npm.cmd run build
node tests/hive-interruption-r194.browser.mjs after --ephemeral
node tests/lineage-reload-qa204.browser.mjs after --ephemeral
```
