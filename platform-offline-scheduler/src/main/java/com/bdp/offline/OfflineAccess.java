package com.bdp.offline;

/** 控制面提供請求身份。排程執行緒不可沿用瀏覽器身份或從請求體決定權限。 */
public interface OfflineAccess {
    /** 回傳已解析的有效環境主鍵。 */
    long environment();
    /** 回傳當前審計名稱。 */
    String username();
    /** 缺少指定環境的操作權限時拋出禁止存取例外。 */
    void require(String code);
}
