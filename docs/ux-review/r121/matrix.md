# R121　手機確認單句 SQL

在 R116（4ef5350）的 Doris 長查詢預覽，375 × 812 的按鈕下緣落在 y=825。短螢幕上展開原始 SQL 時還得再捲動才能看到取消與確認鍵。原版可以捲動，不應把這項問題描述成無法查詢。

## 設計與重現

僅變更編輯器單句確認窗。將內容與底部操作分區，讓日期、SQL、風險提示與規則可以捲動。窄螢幕已滿寬時收起無作用的放大鍵。按鈕高度至少 44 像素，底部預留安全區。特別短的畫面仍保留外層捲動。未更改執行、預覽或寫入確認邏輯。

| 情境 | 修改前 | 修改後 |
| --- | --- | --- |
| 開啟含兩個日期參數的長 SQL | 8/12 組至少一鍵被裁切，最差超出畫面 295px | 0/12。375 寬繁中按鈕下緣 y=800 |
| 展開原始 SQL | 12/12 組裁切，最差超出 449px | 0/12。兩鍵都可點擊，長文字可捲動 |
| 修改日期、預覽、展開規則及取消 | 未計入修改前數字 | 12/12 通過。日期改動後先停用確認，重新預覽才開放，Tab 回到取消，Enter 保留原稿 |
| UPDATE 預覽 | 未計入修改前數字 | 12/12 通過。未勾選停用、勾選開放、取消勾選再次停用。Escape 關閉，未執行寫入 |

[375 繁中原版](evidence/before-zh-TW-375-preview.png) · [修正後](evidence/after-zh-TW-375-preview.png) · [320 捲動至預覽](evidence/after-zh-TW-320-scrolled.png) · [375 英文原版](evidence/before-en-375-details.png) · [修正後](evidence/after-en-375-details.png) · [原版測量](evidence/r121-before.log) · [修後測量](evidence/r121-after.log)

## 隔離驗證

- 由 [confirm-layout.browser.mjs](../../../platform-ui/tests/confirm-layout.browser.mjs) 重啟回環靜態站，使用 Edge 和合成回覆。繁中、簡中、英文、日文各驗 320 × 480、375 × 812 與 1366 × 768。量測按鈕邊界與命中、SQL 長行換行、日期重新預覽、鍵盤順序及核對寫入。原版 index-B9e0rhpV.js，修改後 index-Be6NJ2mN.js。
- 在 platform-ui 執行 `npm run build` 和 `npm test`，再執行 `node tests/confirm-layout.browser.mjs after`。比較原版時，在獨立樹以 4ef5350 的 dist 和同一份測試附加 `--before`。需要本機 Edge 和 Playwright。截圖在 target/r121-shots。
- 首次單元測試發現 Node 載入元件時不能處理 CSS。改由既有樣式入口匯入並重建，203 項前端測試通過。doris-recovery、execution-scope、clock-hive、run-output 四組既有瀏覽器腳本全部重跑通過。站點均已關閉，沒有寫入抵達站點或未捕捉錯誤。
- 這些數字為瀏覽器視窗與觸控模擬，未驗手機原生日期選擇器、軟鍵盤、螢幕朗讀或其他瀏覽器。真實 Doris 的合成資料查詢由整合站獨立驗證。
