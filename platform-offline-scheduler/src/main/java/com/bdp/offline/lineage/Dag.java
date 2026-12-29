package com.bdp.offline.lineage;

import java.util.*;

/** 純函數圖運算。上層必須在同一環境的交易鎖內重讀圖、驗環及保存。 */
public final class Dag {
    private Dag() {}

    private record Key(long id, int offset) {}

    /** 決策以「上游、相對週期」識別，避免排除當期時一併刪除歷史依賴。 */
    public record Edge(long upstreamId, int cycleOffset, String decision) {
        public Edge {
            if (upstreamId < 1 || cycleOffset > 0 || decision == null || !Set.of(
                    "AUTO_CONFIRMED", "AUTO_SUGGESTED", "MANUAL_PINNED", "MANUAL_EXCLUDED").contains(decision)) {
                throw new IllegalArgumentException("上游、週期或決策無效");
            }
        }

        /** 僅已確認與人工鎖定的邊可阻塞執行，候選與排除記錄僅供決策。 */
        public boolean active() {
            return "AUTO_CONFIRMED".equals(decision) || "MANUAL_PINNED".equals(decision);
        }

        private Key key() { return new Key(upstreamId, cycleOffset); }
    }

    /** 同一份解析快照的完整結果與決策差異。多候選保留表到任務的對應供人工選擇。 */
    public record Resolution(List<Edge> edges, Set<TableId> unresolved, Map<TableId,List<Long>> multiple,
                             Set<Edge> added, Set<Edge> removed) {}

    /**
     * 將已發佈生產者與舊決策合併。外部基表交由探針處理，不能臆造生產者。
     * @param taskId 消費者識別碼，排除當期自環
     * @param result 靜態分析結果
     * @param producers 已驗證完整座標與環境的候選
     * @param previous 草稿中既有決策，同一上游及週期只允許一項
     * @return 新圖及變更差異，不修改輸入
     * @throws IllegalArgumentException 舊決策互斥
     */
    public static Resolution resolve(long taskId, SqlLineage.Result result,
                                     Map<TableId, ? extends Collection<Long>> producers,
                                     Collection<Edge> previous) {
        var merged = new LinkedHashMap<Key, Edge>();
        var unresolved = new LinkedHashSet<TableId>();
        var multiple = new LinkedHashMap<TableId, List<Long>>();
        boolean trusted = "AST".equals(result.confidence()) && result.warnings().isEmpty();
        // 解析不確定時保留所有舊邊，避免降級造成既有閘門無聲消失。
        for (Edge edge : previous) {
            if (!trusted || edge.decision().startsWith("MANUAL_") || edge.cycleOffset() < 0) {
                Edge conflict = merged.putIfAbsent(edge.key(), edge);
                if (conflict != null && !edge.equals(conflict)) {
                    throw new IllegalArgumentException("同一上游及週期不能並存相衝突的決策");
                }
            }
        }
        for (TableId table : result.inputs()) {
            Collection<Long> candidates = producers.get(table);
            List<Long> ids = candidates == null ? List.of()
                    : candidates.stream().filter(id -> id != taskId).distinct().sorted().toList();
            if (ids.isEmpty()) unresolved.add(table);
            if (ids.size() > 1) multiple.put(table, ids);
            String decision = trusted && ids.size() == 1 ? "AUTO_CONFIRMED" : "AUTO_SUGGESTED";
            for (long id : ids) {
                Edge incoming = new Edge(id, 0, decision);
                // 同一任務可供應多個表。只要其中一個有唯一可信來源，就必須保留該依賴。
                merged.merge(incoming.key(), incoming, (existing, next) ->
                        "AUTO_SUGGESTED".equals(existing.decision()) ? next : existing);
            }
        }
        return new Resolution(List.copyOf(merged.values()), Set.copyOf(unresolved), Map.copyOf(multiple),
                difference(merged.values(), previous), difference(previous, merged.values()));
    }

    private static Set<Edge> difference(Collection<Edge> left, Collection<Edge> right) {
        Set<Edge> result = new HashSet<>(left);
        result.removeAll(new HashSet<>(right));
        return Set.copyOf(result);
    }

    /** 取同週期有效邊，歷史依賴由實例層按邏輯週期檢核，不加入當期拓撲。 */
    public static List<Long> sameCycle(Collection<Edge> edges) {
        return edges.stream().filter(edge -> edge.active() && edge.cycleOffset() == 0)
                .map(Edge::upstreamId).distinct().toList();
    }

    private record Frame(long id, Iterator<Long> parents) {}

    /**
     * 以顯式堆疊進行三色 DFS，避免長鏈遞迴耗盡 JVM 堆疊。
     * @param upstreams 消費者到同週期上游的映射，未列出的葉節點視為無依賴
     * @return 第一條閉合路徑（首尾相同），無環回傳空串列，時間與空間上界均為線性
     */
    public static List<Long> cycle(Map<Long, ? extends Collection<Long>> upstreams) {
        Set<Long> done = new HashSet<>();
        Map<Long, Integer> onPath = new HashMap<>();
        List<Frame> stack = new ArrayList<>();
        for (long root : upstreams.keySet()) {
            if (done.contains(root)) continue;
            stack.add(new Frame(root, upstreams.get(root).iterator()));
            onPath.put(root, 0);
            while (!stack.isEmpty()) {
                Frame current = stack.get(stack.size() - 1);
                if (!current.parents().hasNext()) {
                    stack.remove(stack.size() - 1);
                    onPath.remove(current.id());
                    done.add(current.id());
                    continue;
                }
                long next = current.parents().next();
                if (done.contains(next) || !upstreams.containsKey(next)) continue;
                Integer start = onPath.putIfAbsent(next, stack.size());
                if (start != null) {
                    // 回邊只封閉當前路徑的一部分，前綴節點並非環路成員。
                    List<Long> path = new ArrayList<>();
                    for (int i = start; i < stack.size(); i++) path.add(stack.get(i).id());
                    path.add(next);
                    return List.copyOf(path);
                }
                stack.add(new Frame(next, upstreams.get(next).iterator()));
            }
        }
        return List.of();
    }

    /**
     * 從根任務按反向索引找出受影響的下游閉包。入列即去重，菱形匯聚只補算一次。
     * @param root 起點，包含於結果
     * @param upstreams 消費者到上游的映射
     * @return 廣度優先排列的不可變集合，實際啟動仍須由調度器判斷依賴
     */
    public static Set<Long> downstream(long root, Map<Long, ? extends Collection<Long>> upstreams) {
        Map<Long, List<Long>> children = new HashMap<>();
        upstreams.forEach((child, parents) -> parents.forEach(parent ->
                children.computeIfAbsent(parent, k -> new ArrayList<>()).add(child)));
        Set<Long> visited = new LinkedHashSet<>();
        Deque<Long> queue = new ArrayDeque<>();
        visited.add(root);
        queue.add(root);
        while (!queue.isEmpty()) {
            for (long child : children.getOrDefault(queue.remove(), List.of())) {
                if (visited.add(child)) queue.add(child);
            }
        }
        return Collections.unmodifiableSet(visited);
    }
}
