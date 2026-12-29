package com.bdp.server;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 從真實歷史遷移建立記憶體資料庫，避免測試自行重建錯誤的舊表結構。 */
class OfflineSchemaTest {
    private final DriverManagerDataSource source = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
    private final JdbcTemplate db = new JdbcTemplate(source);

    @Test
    void uniqueSlotAndReverseIndexes() {
        Flyway.configure().dataSource(source).load().migrate();
        String insert = """
                insert into bdp_offline_task_instance(task_id,version_no,slot,biz_time,priority,state,
                    attempt_no,ready_at,created_at,updated_at) values(1,1,'CRON',100,0,'QUEUED',0,0,0,0)
                """;
        db.update(insert);
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> db.update(insert));
        assertEquals(3, db.queryForObject("""
            select count(*) from information_schema.indexes where lower(index_name)
            in ('ix_dependency_reverse','ix_instance_queue','ix_lineage_hash')
            """, Integer.class));
    }

    @Test
    void upgradePreservesAccountsAndPrivileges() {
        Flyway.configure().dataSource(source).target("4").load().migrate();
        for (String role : new String[]{"ADMIN", "OPERATOR", "VIEWER"}) {
            db.update("insert into bdp_user(username,display_name,password_hash,role) values(?,?,?,?)",
                    role, role, UUID.randomUUID().toString(), role);
        }
        var flyway = Flyway.configure().dataSource(source).load();
        flyway.migrate();
        flyway.validate();
        assertEquals(0, flyway.migrate().migrationsExecuted);
        assertEquals(java.util.List.of("SUPER_ADMIN","PLATFORM_OPS","VIEWER"),
                db.queryForList("select role_code from bdp_user_role where env_scope='ALL' order by user_id", String.class));
        assertEquals(5, db.queryForObject("select count(*) from bdp_role where builtin", Integer.class));
        assertEquals(0, db.queryForObject("""
            select count(*) from bdp_role_permission where role_code in ('VIEWER','PLATFORM_OPS')
            and (permission_code like 'scheduler:%' or permission_code='admin:rbac:manage')
            """, Integer.class));
    }
}
