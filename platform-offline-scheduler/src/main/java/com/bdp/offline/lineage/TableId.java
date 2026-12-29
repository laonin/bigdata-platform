package com.bdp.offline.lineage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 可跨資料源比對的實體表座標。未提供實體識別時禁止使用空字串代表「任意」。
 * 環境、叢集由控制面解析；庫表保留大小寫，避免連到大小寫相異的實體表。
 */
public record TableId(String env, String cluster, String database, String table) {
    public TableId {
        env = required(env);
        cluster = required(cluster);
        database = required(database);
        table = required(table);
    }

    private static String required(String part) {
        if (part == null || part.isBlank() || part.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("實體表座標不完整或含控制字元");
        }
        return part;
    }

    /** 去除 SQL 識別符引號，保留引號內的空白、點號及雙寫轉義。 */
    static String unquote(String raw) {
        if (raw == null || raw.length() < 2) return raw;
        char first = raw.charAt(0);
        if ((first == '`' || first == '"') && first == raw.charAt(raw.length() - 1)) {
            String mark = String.valueOf(first);
            return raw.substring(1, raw.length() - 1).replace(mark + mark, mark);
        }
        return raw;
    }

    /** 四個欄位各以十進位 UTF-8 位元組長度與冒號定界，不受資料內容中的分隔符影響。 */
    public String fqn() {
        return frame(env) + frame(cluster) + frame(database) + frame(table);
    }

    private static String frame(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length + ":" + value;
    }

    /** 回傳小寫 SHA-256 索引鍵。命中後仍須比對完整座標，不能只依賴雜湊。 */
    public String hash() {
        try {
            byte[] bytes = fqn().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("執行環境缺少 SHA-256", e);
        }
    }
}
