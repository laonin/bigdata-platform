package com.bdp.offline.engine;

import com.bdp.common.exception.BdpException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.OptionalLong;
import java.util.UUID;

/**
 * 以資料庫單一租約列串行化調度權交接。每個控制面行程使用獨立身份，
 * 同一主機重啟也不能繼承先前行程持有的租約或世代。
 */
@Service
public class LeaderLease {
    private static final int PARTITION = 1;
    private final String holder = UUID.randomUUID().toString();
    private final JdbcTemplate db;
    private final int leaseSeconds;

    /** 租期單位為秒，續租週期須小於此值，通常取租期的三分之一。 */
    public LeaderLease(JdbcTemplate db, @Value("${bdp.scheduler.lease-seconds:30}") int leaseSeconds) {
        if (leaseSeconds <= 0) throw new IllegalArgumentException("租期必須為正秒數");
        this.db = db;
        this.leaseSeconds = leaseSeconds;
    }

    /**
     * 以獨立短交易取得或續租，例外時回滾。呼叫端不得先持有租約列鎖。
     * @return 當前持有的單調世代；其他節點持有未過期租約時回傳空值
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public OptionalLong tryAcquire() {
        lockPartition();
        // 先等到列鎖再取當前時間，避免 MySQL 把等鎖前的語句開始時間當作續租時間。
        // 同一節點若逾期後重新取得，也要推進世代，隔離長時間停頓前的舊工作。
        db.update("""
                UPDATE bdp_scheduler_leader_lock
                SET epoch = CASE WHEN expires_at <= CURRENT_TIMESTAMP(3) THEN epoch + 1 ELSE epoch END,
                    holder = ?, expires_at = TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(3))
                WHERE id = ? AND (holder = ? OR expires_at <= CURRENT_TIMESTAMP(3))
                """, holder, leaseSeconds, PARTITION, holder);
        // 同一毫秒續租可能未改變任何值，不能用驅動回報的 changed rows 判斷所有權。
        return heldEpoch();
    }

    /**
     * 在每筆調度寫入的同一交易中鎖定租約列，直至業務資料提交或回滾才釋放。
     * 僅在此短交易中執行資料庫操作，網路派發及日誌拉取必須在交易外。
     * @param epoch 取得租約時收到的圍欄世代
     * @throws BdpException 已過期、被接管或世代不符，呼叫端應回滾且中止本輪
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void require(long epoch) {
        lockPartition();
        OptionalLong current = heldEpoch();
        if (current.isEmpty() || current.getAsLong() != epoch) {
            throw new BdpException("STALE_LEADER", "調度租約已失效，請交由現任節點處理", 409);
        }
    }

    private void lockPartition() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("租約檢核必須與受保護寫入共用交易");
        }
        db.queryForObject("SELECT epoch FROM bdp_scheduler_leader_lock WHERE id = ? FOR UPDATE",
                Long.class, PARTITION);
    }

    private OptionalLong heldEpoch() {
        // 鎖定讀在 MySQL REPEATABLE READ 下仍讀取最新版本，避免舊快照使過期操作通過。
        return db.query("""
                SELECT epoch FROM bdp_scheduler_leader_lock
                WHERE id = ? AND holder = ? AND expires_at > CURRENT_TIMESTAMP(3) FOR UPDATE
                """, rs -> rs.next() ? OptionalLong.of(rs.getLong(1)) : OptionalLong.empty(), PARTITION, holder);
    }
}
