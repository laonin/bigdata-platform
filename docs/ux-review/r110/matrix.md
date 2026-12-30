# R110　HBase 連續翻頁的鍵盤焦點

基線 dcbbf8b。R104 整合測試在 1366 日語用 Enter 進入第三頁時逾時，畫面留在第二頁。原測試重跑也曾成功。另以受控幀時序穩定重現一個可造成相同現象的問題，沒有原始失敗當時的焦點事件可唯一歸因。

## 問題與處理

鍵盤翻至第二頁，畫面已更新，使用者再把焦點移回「下一頁」。延後執行的舊分頁回呼看到同一顆按鈕，會把焦點移到頁碼上。此時 Enter 沒有作用。現在在該頁資料更新至 DOM 時處理焦點，遇到已取消請求、頁面不符或使用者已選其他控制項就不移動焦點。未更改後端、游標、載入行為與資料格式。

## 實測

隔離站 127.0.0.1 啟動、關閉、重啟，Edge 159，合成 GET 與鍵盤，沒有接真實 HBase。用相同回覆，暫存第二頁抵達時的動畫幀，先把焦點從上一頁移至下一頁再放行該幀。用真正的鍵盤事件送出 Enter，不在送出時重新指定按鈕。每個畫面修正前停在第二頁，共兩次列查詢。修正後到第三頁，共三次列查詢，游標及列鍵逐一比對。

| 視窗 | 語言 | 修正前 | 修正後 |
| --- | --- | --- | --- |
| 375 | 繁中 | [焦點被頁碼取走](before-375-focus-zh-TW.png) | [第三頁](after-375-focus-zh-TW.png) |
| 375 | 日文 | [焦點被頁碼取走](before-375-focus-ja.png) | [第三頁](after-375-focus-ja.png) |
| 1366 | 繁中 | [焦點被頁碼取走](before-1366-focus-zh-TW.png) | [第三頁](after-1366-focus-zh-TW.png) |
| 1366 | 日文 | [焦點被頁碼取走](before-1366-focus-ja.png) | [第三頁](after-1366-focus-ja.png) |

基線 index-BALzo3EK.js，修正後 index-CdzDCVQx.js。TypeScript、Vite 及四項顯示單元測試通過。對同一建置再次獨立重啟，原 R104 的四語、兩個尺寸各 19 次合成列查詢均通過，舊版 checkRows 與 checkWorkspace 回歸通過。這是瀏覽器模擬的窄屏測試，未驗證實機外接鍵盤或真實叢集。

## 複驗

在 platform-ui 以本機已安裝的相依套件建置，先將基線前端放到 ../target/r110/before，修正後放到 ../target/r110/after。BDP_PW 指到已安裝的 Playwright 套件。以下命令會重建對應的測試截圖。

```
node tests/hbase-r104.browser.mjs --focus-probe --before
node tests/hbase-r104.browser.mjs --focus-probe
node --test tests/hbase-display-r104.test.mjs
```
