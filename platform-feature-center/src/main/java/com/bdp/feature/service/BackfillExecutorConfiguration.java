package com.bdp.feature.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
public class BackfillExecutorConfiguration {
    @Bean
    public BackfillExecutor backfillExecutor(Environment env, ObjectMapper mapper) {
        boolean dev = env.getProperty("bdp.security.dev-mode", Boolean.class, false);
        String mode = env.getProperty("bdp.backfill.mode", "ISOLATED_WORKER");
        if ("LOCAL_DEV_SUBPROCESS".equals(mode)) {
            return new LocalDevSubprocessBackfillExecutor(dev, mapper,
                    env.getProperty("bdp.python.executable", "python3"),
                    env.getProperty("bdp.backfill.runner-path", "offline-backfill-runner/backfill_runner.py"),
                    env.getProperty("bdp.backfill.timeout-seconds", Long.class, 35L));
        }
        if (!"ISOLATED_WORKER".equals(mode)) throw new IllegalStateException("Unknown backfill mode: " + mode);
        return new IsolatedWorkerBackfillExecutor(mapper,
                env.getProperty("bdp.backfill.worker.url", ""),
                env.getProperty("bdp.backfill.worker.shared-secret", ""),
                env.getProperty("bdp.backfill.worker.ca-cert-path", ""),
                env.getProperty("bdp.backfill.worker.ca-cert-pem", ""),
                env.getProperty("bdp.backfill.worker.client-cert-path", ""),
                env.getProperty("bdp.backfill.worker.client-key-path", ""),
                env.getProperty("bdp.backfill.timeout-seconds", Long.class, 35L));
    }
}
