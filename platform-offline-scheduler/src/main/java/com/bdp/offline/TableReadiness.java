package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

import static com.bdp.offline.Tasks.check;

/**
 * 將外部基表就緒訊號保存為版本化的單調業務水位。每個任務版本一列，
 * 不為每個週期增加資料，也不與維護閘門的狀態鍵共用命名空間。
 */
@Service
public class TableReadiness implements BaseTableProbe {
    private final TaskStore store;
    private final JdbcTemplate db;

    public TableReadiness(TaskStore store) {
        this.store = store;
        this.db = store.db;
    }

    /** enabled=true 且 readyThrough=null 表示先設置等待條件，尚未收到首個 UTC 毫秒水位。 */
    public record Signal(int versionNo, String fqnHash, boolean enabled, Long readyThrough) {}
    /** 未設置的來源不影響既有排程；水位只適用於該任務的該發佈版本。 */
    public record Input(String fqnHash, String fqn, boolean enabled, Long readyThrough) {}
    private record Watermarks(Map<String,Long> values) {}
    private static final long NOT_READY = Long.MIN_VALUE;

    private String key(long taskId, int version) {
        // task_id 全平臺唯一且軟刪除不回收。讀寫 API 仍須單獨核驗其環境。
        return "OFFLINE_READY:" + taskId + ":" + version;
    }

    private Map<String,Long> read(long taskId, int version) {
        return db.query("SELECT detail_json FROM bdp_system_state WHERE state_key=?",
                (r, i) -> store.decode(r.getString(1), Watermarks.class).values, key(taskId, version))
                .stream().findFirst().orElse(Map.of());
    }

    /** 未設定時直接放行。任何一個水位落後都必須保持等待，不串用其他版本或試跑結果。 */
    @Override
    public boolean ready(long env, long taskId, int version, long bizTime) {
        return read(taskId, version).values().stream().allMatch(value -> value != NOT_READY && value >= bizTime);
    }

    /** 查詢已發佈輸入與水位，禁止以任意外部座標建立不存在的輸入。 */
    @Transactional(readOnly = true)
    public List<Input> inputs(long env, long taskId, int version) {
        Tasks.Task task = store.task(env, taskId);
        check(version > 0 && version <= task.publishedNo(), "INVALID_VERSION");
        Map<String,Long> values = read(taskId, version);
        return db.query("""
                SELECT fqn_hash,fqn FROM bdp_offline_task_lineage WHERE task_id=? AND version_no=?
                AND direction='INPUT' ORDER BY fqn_hash
                """, (r, i) -> {
            String hash = r.getString(1);
            Long value = values.get(hash);
            return new Input(hash, r.getString(2), value != null, Objects.equals(value, NOT_READY) ? null : value);
        }, taskId, version);
    }

    /**
     * 與發佈共用環境列鎖，防止兩個來源的更新相互覆蓋。拒絕過期訊號，例外時不提交任何異動。
     * @param env 由授權控制面解析的當前環境
     * @param taskId 消費任務
     * @param signal 已發佈輸入表識別與就緒水位
     * @return 更新後該版本全部輸入
     */
    @Transactional
    public List<Input> signal(long env, long taskId, Signal signal) {
        store.lock(env);
        int version = signal.versionNo;
        List<Input> inputs = inputs(env, taskId, version);
        check(inputs.stream().anyMatch(input -> input.fqnHash.equals(signal.fqnHash)), "UNKNOWN_INPUT");
        Map<String,Long> values = new TreeMap<>(read(taskId, version));
        boolean existing = !values.isEmpty();
        if (signal.enabled) {
            long next = signal.readyThrough == null ? NOT_READY : signal.readyThrough;
            if (next < values.getOrDefault(signal.fqnHash, NOT_READY)) {
                throw new BdpException("STALE_WATERMARK", "就緒訊號早於既有水位", 409);
            }
            values.put(signal.fqnHash, next);
        } else {
            values.remove(signal.fqnHash);
        }
        String key = key(taskId, version);
        String json = store.json(new Watermarks(values));
        check(json.length() < 64000, "TOO_MANY_WATERMARKS");
        if (values.isEmpty()) {
            db.update("DELETE FROM bdp_system_state WHERE state_key=?", key);
        } else if (existing) {
            db.update("UPDATE bdp_system_state SET detail_json=?,updated_at=CURRENT_TIMESTAMP WHERE state_key=?", json, key);
        } else {
            db.update("INSERT INTO bdp_system_state(state_key,state_value,detail_json) VALUES(?,'INPUT_WATERMARKS',?)",
                    key, json);
        }
        return inputs(env, taskId, version);
    }
}
