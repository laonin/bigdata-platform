# R47 HBase 列瀏覽前端協議

現有 GET `.../tables/{table}/rows`，權限及 ApiResponse 包裝不變。

| 方向 | 欄位 | 約定 |
| --- | --- | --- |
| 請求 | `startRow?: string` | 手動輸入的 UTF-8 文字起點，含當列。反斜線、看似游標的字串均按字面，不做反轉義。 |
| 請求 | `prefix?: string` | 原始 UTF-8 前綴。首查與續頁都傳同一值，與起點取交集。 |
| 請求 | `cursor?: string` | 續頁時原樣傳上次的 nextCursor，省略 startRow。不可同傳非空 startRow。 |
| 回應 | `nextCursor: string \| null` | 不透明的版本化 URL 安全字串，指向第一筆尚未回傳的原始鍵，文字與二進位都提供。末頁為 null。 |
| 回應 | `nextStartRow: string \| null` | 相容舊版，僅無損文字鍵提供。二進位鍵與末頁均為 null。 |
| 回應 | `hasMore: boolean` | 有下一頁時為 true。新前端以 hasMore 且 nextCursor 有值決定能否續頁。 |

- 首查、省略游標的重新搜尋、切換環境／叢集／表、變更起點或前綴時重置游標。續頁保留 prefix 與 limit。不要把游標寫入手動輸入框，不要 trim 鍵或游標。
- `rows[].rowkey` 僅供顯示，`rowkeyBinary` 為二進位標記。顯示相同的二進位鍵與字面文字鍵可能是兩筆資料。不要用顯示字串單獨 當唯一鍵，亦不可由它推導 cursor。頁內可用頁碼與索引識別。
- 無效、空白或空字串 cursor，或 cursor 與非空 startRow 同傳，回 `INVALID_ARGUMENT` 400。不得自動退回首列。請求不帶 cursor 時既有文字起點仍有效。
- 若需相容舊後端，只有缺少 nextCursor 欄位且已知下一鍵為純文字時才可沿用舊 nextStartRow。無法辨別時提示重新查詢，不要解析顯示用的 `\xNN`。
