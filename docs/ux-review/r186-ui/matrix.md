# R186 查詢維度的空白欄位

前端與後端 b28c2ad 均基於 685e963。後端的 Groovy、回補和核對 SQL 差分記錄見 [R186](../r186/matrix.md)。前端使用本機 Edge、隔離帳戶資料替身、靜態 dist 和全部攔截的 API，不作端到端引擎成功聲明。

| 動作 | 原版 50466 | 改版 51352 |
|---|---|---|
| user_id 有值，currency 僅有 U+2003，Enter | 送 1 次，合成回應命中 9 | 送 0 次，欄位標示無效並提示，預覽顯示 ? |
| ASCII 空格、U+00A0、3000、2003 與 202F 組合、0085、1680、205F、2028 與 2029 | 未逐項操作 | 每組 0 請求，保留編輯 |
| U+00A0 前綴 BTC，再輸入 BTC | 未逐項操作 | 顯示前綴代碼。請求逐字不同，合成結果先 4 後 5，未合併 |
| 等待查詢時把 user_id 換為全形空格 | 未測 | 延遲的舊回應不能顯示在新欄位下 |

375×812 觸控與 1366×768 鍵盤，各跑繁中、簡中、英文、日文。改前改後各 8 組通過，無外部請求、無頁面錯誤，測試站均已關閉。首次改後 52542 驗證請求值，51352 追加區別 4 與 5 的顯示。兩次建置皆有原有的 500 kB 分包提醒。Node 226/226，OpenSpec ai-feature-dialogue strict 通過。範圍限定 Unicode White_Space，未改字形、完整鍵查詢或已發佈腳本。

從 platform-ui 重跑，需本機 Playwright 與 Edge。基線可用同一腳本加 before 參數。

```powershell
npm.cmd run build
node --test --test-concurrency=1 tests/*.test.mjs
node tests/inspect-whitespace-r186.browser.mjs after
```

[原畫面](before-zh-TW-375-space.png) · [空值提示](after-zh-TW-375-space.png) · [可辨別的原鍵](after-zh-TW-375-key.png) · [桌面](after-en-1366-key.png)
