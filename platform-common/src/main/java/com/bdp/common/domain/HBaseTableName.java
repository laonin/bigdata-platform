package com.bdp.common.domain;

import com.bdp.common.exception.BdpException;

/** One representation for HBase lock keys, datasource metadata and runtime clients. */
public record HBaseTableName(String namespace, String qualifier) {
    public static HBaseTableName parse(String namespace, String table) {
        String ns = namespace == null ? "" : namespace.trim();
        String name = table == null ? "" : table.trim();
        int split = name.indexOf(':');
        if (split >= 0) {
            String prefix = name.substring(0, split);
            if (prefix.isEmpty() || (!ns.isEmpty() && !prefix.equals(ns))) {
                throw new BdpException("INVALID_TABLE_NAME", "Conflicting HBase namespace", 400);
            }
            ns = prefix;
            name = name.substring(split + 1);
        }
        if (ns.isEmpty()) {
            ns = "default";
        }
        if (!ns.matches("[A-Za-z0-9_]{1,128}") || !name.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")) {
            throw new BdpException("INVALID_TABLE_NAME", "Invalid HBase namespace or qualifier", 400);
        }
        return new HBaseTableName(ns, name);
    }

    public String canonical() {
        // HBase itself renders default:table as table.
        return "default".equals(namespace) ? qualifier : namespace + ":" + qualifier;
    }
}
