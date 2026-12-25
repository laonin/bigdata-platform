package com.bdp.flink.callback;

import com.bdp.common.dto.flink.FeatureLoadAckRequestDto;
import com.bdp.flink.control.AttemptUnauthorizedException;
import com.bdp.flink.control.ControlPlaneTransientException;
import com.bdp.flink.control.TransientRuntimeCredentialManager;
import com.bdp.flink.control.ControlPlaneClientConfig;
import com.bdp.flink.control.ControlPlaneWorkloadClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Serializable;
import java.util.Objects;

/**
 * Pluggable reporter delivering per-attempt, per-subtask {@link FeatureLoadAckRequestDto} payloads
 * (including {@code lifecycleStage}, {@code catchupCompleted}, {@code checkpointId}, and
 * {@code lateDroppedEvents}) to the BDP control plane.
 */
@FunctionalInterface
public interface FeatureAckReporter extends Serializable {

    void reportAck(FeatureLoadAckRequestDto ack);

    static FeatureAckReporter noop() {
        return ack -> {
        };
    }

    static FeatureAckReporter fromControlPlane(ControlPlaneClientConfig clientConfig) {
        Objects.requireNonNull(clientConfig, "clientConfig is required");
        return new ControlPlaneHttpAckReporter(clientConfig, 4, 200L);
    }

    final class ControlPlaneHttpAckReporter implements FeatureAckReporter {
        private static final long serialVersionUID = 1L;
        private static final Logger LOG = LoggerFactory.getLogger(ControlPlaneHttpAckReporter.class);

        private final ControlPlaneClientConfig clientConfig;
        private final int maxRetries;
        private final long initialBackoffMs;
        private transient ControlPlaneWorkloadClient workloadClient;

        public ControlPlaneHttpAckReporter(ControlPlaneClientConfig clientConfig,
                                           int maxRetries,
                                           long initialBackoffMs) {
            this.clientConfig = Objects.requireNonNull(clientConfig, "clientConfig is required");
            this.maxRetries = Math.max(1, maxRetries);
            this.initialBackoffMs = Math.max(50L, initialBackoffMs);
        }

        @Override
        public void reportAck(FeatureLoadAckRequestDto ack) {
            if (ack == null) {
                return;
            }
            if (workloadClient == null) {
                workloadClient = clientConfig.createClient();
            }
            long backoff = initialBackoffMs;
            for (int i = 1; i <= maxRetries; i++) {
                try {
                    workloadClient.postFeatureLoadAck(ack);
                    return;
                } catch (AttemptUnauthorizedException unauthorized) {
                    TransientRuntimeCredentialManager.getInstance().revoke(clientConfig.getAttemptId(), unauthorized);
                    throw unauthorized;
                } catch (Exception ex) {
                    LOG.warn("Control-plane ACK attempt {}/{} failed for featureId={} stage={}",
                            i, maxRetries, ack.getFeatureId(), ack.getLifecycleStage());
                    if (i < maxRetries) {
                        try {
                            Thread.sleep(backoff);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new ControlPlaneTransientException(null, "ACK interrupted");
                        }
                        backoff = Math.min(backoff * 2L, 3_000L);
                    }
                }
            }
            throw new ControlPlaneTransientException(null, "ACK delivery not confirmed");
        }
    }
}
