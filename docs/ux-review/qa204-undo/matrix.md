# QA204-Undo　更改天數後重新整理需求

父提交 R205 `117c8ecb2ee08cb6e0c344ed1e4e3e7ae9e9f8b2`。對照主審 R204/Daily/rules-20261231-151847/browser.json，使用 Edge、合成綁定、Spring MockMvc 與拋棄式 H2，重走原始流程。對話端點走當輪平台程式。登入與目錄為替身，模型若被呼叫即測試失敗。

## 觀察與證據

| 動作 | 實測 |
| --- | --- |
| 首次輸入最近三天每位用戶出金最大折 U 金額 → 改成七天 → 只看成功 | 改前四種語言均攔稿，編輯只帶回最後的「只看成功」。原稿及改天數稿使用同一 ID，修訂由 r1 到 r2。 |
| 依上一版整理完整需求 | 僅連續、未編輯、綁定與版本相符的編譯 r1、r2 才有入口。七天從每位用戶最後合格出金的 UTC 日往前算。標明正額、逐筆折算 USD 再取最大值，取消成功限制可能納入未成功出金。 |
| 保留輸入、Enter 開啟、Esc 取消、再次開啟並確認 | 取消保留前後空白與原字。兩次開啟至確認共新增 0 次對話請求。舊稿失效，無法恢復審稿或沿用同意。 |
| 另按送出 | 新增 1 輪。新 ID，604800 秒，user_id、WITHDRAW、MAX、amount、usd_rate 與七天版本相同。換匯同意未勾選。 |
| 手改、來源或結果庫升版、匯率升版、額外限制、重複成功條件 | 無整理提議，無稿。無法核對時提供來源與完整條件輸入入口，不再複製失敗的短句。歷史、換會話及其他作用域沒有可用的同頁證據。 |

| 語言與尺寸 | 改前 | 改後 | 風險與回填 | 新稿 |
| --- | --- | --- | --- | --- |
| zh-TW 375×812 | [短句](before-zh-TW-edit-only.png) | [入口](after-zh-TW-offer.png) | [確認](after-zh-TW-preview.png) | [審稿](after-zh-TW-renewed.png) |
| zh-CN 375×812 | [短句](before-zh-CN-edit-only.png) | [入口](after-zh-CN-offer.png) | [確認](after-zh-CN-preview.png) | [審稿](after-zh-CN-renewed.png) |
| en 1366×768 | [短句](before-en-edit-only.png) | [入口](after-en-offer.png) | [確認](after-en-preview.png) | [審稿](after-en-renewed.png) |
| ja 320×568 | [短句](before-ja-edit-only.png) | [入口](after-ja-offer.png) | [確認](after-ja-preview.png) | [審稿](after-ja-renewed.png) |

## 驗證與限制

早期實作錯把編譯修訂當首稿，其後首版中文整理文字也不能通過完整需求文法。均由實際送出和取得新審稿的斷言發現，最終採既有支援句式，沒有調寬成功條件或編譯文法。精確還原仍只適用原規則所認定的完整原句。多次改期、中間多輪、舊歷史和無法核對的其他聚合暫不整理。

平台 AiFeatureDialogueTest 53 通過、0 跳過，含瀏覽器 3 條流程各四語（本案、R95 原句及 R125 知識問答）。前端建置和 235 項單元通過，OpenSpec 嚴格驗證通過。合成回環埠 51676、51678、58479、58481、59874、59876、57653、57655、52443、49538 收尾時均未監聽。未使用實體手機、MySQL、模型或業務環境，未確認上線。

在隔離測試環境準備 Node、Playwright、Chrome 或設 R72_CHROME 指向 Edge、JDK 17、Python 和 Maven 離線快取。工作樹根執行以下命令。前測在父版本僅帶入瀏覽器腳本及測試橋接，使用 r204-before 及 AiFeatureDialogueTest#withdrawalBrowser。

```text
npm --prefix platform-ui run build
npm --prefix platform-ui test
mvn -o -pl platform-server -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=AiFeatureDialogueTest -Dr72.browser=r204-after test
openspec validate production-ai-history-knowledge --strict --no-interactive
```
