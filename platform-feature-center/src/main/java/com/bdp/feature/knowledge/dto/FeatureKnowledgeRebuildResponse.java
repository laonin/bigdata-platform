package com.bdp.feature.knowledge.dto;

import java.time.Instant;

public class FeatureKnowledgeRebuildResponse {
    private int totalConfirmedFeatures;
    private int upsertedCount;
    private int removedOrphanCount;
    private Instant rebuiltAt;

    public int getTotalConfirmedFeatures() { return totalConfirmedFeatures; }
    public void setTotalConfirmedFeatures(int totalConfirmedFeatures) { this.totalConfirmedFeatures = totalConfirmedFeatures; }
    public int getUpsertedCount() { return upsertedCount; }
    public void setUpsertedCount(int upsertedCount) { this.upsertedCount = upsertedCount; }
    public int getRemovedOrphanCount() { return removedOrphanCount; }
    public void setRemovedOrphanCount(int removedOrphanCount) { this.removedOrphanCount = removedOrphanCount; }
    public Instant getRebuiltAt() { return rebuiltAt; }
    public void setRebuiltAt(Instant rebuiltAt) { this.rebuiltAt = rebuiltAt; }
}
