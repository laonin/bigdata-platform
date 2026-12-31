package com.bdp.offline;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Only the disposable loopback fixture can supply a verified data directory, PID and CA. */
@EnabledIfEnvironmentVariable(named="R89_DIR", matches=".+")
class FrozenDependencyMysqlIT extends FrozenDependencyTest {
    @Override void initDatabase() throws Exception {
        f.setup(new IsolatedBatchMysqlIT().testSource());
    }

    @Override void close() {
        // The fixture owns MySQL shutdown and removes its ephemeral data directory.
    }
}
