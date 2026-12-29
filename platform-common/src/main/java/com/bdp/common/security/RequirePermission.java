package com.bdp.common.security;

import java.lang.annotation.*;

/** 對外業務端點必須明確指定單一 API 權限，由控制面在解析請求體前核驗。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RequirePermission {
    /** 回傳權限目錄中的 API 代碼，父節點不代表隱含授權。 */
    String value();
}
