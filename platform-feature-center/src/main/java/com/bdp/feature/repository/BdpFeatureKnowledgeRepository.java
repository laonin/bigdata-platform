package com.bdp.feature.repository;

import com.bdp.feature.entity.BdpFeatureKnowledgeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface BdpFeatureKnowledgeRepository extends JpaRepository<BdpFeatureKnowledgeEntity, Long> {

    // V1 and V2 can use different MySQL collations. Read both strings in the same
    // statement and compare exactly, without coercion, case folding or an N+1 lookup.
    interface Candidate {
        BdpFeatureKnowledgeEntity getEntry();
        String getLiveCode();
        String getLiveBackfill();

        default boolean matches() {
            var entry = getEntry();
            return getLiveCode() != null && getLiveCode().equals(entry.getFeatureCode())
                    && getLiveBackfill() != null && getLiveBackfill().equals(entry.getBackfillStatus());
        }
    }

    String CANDIDATES = """
            select k as entry, m.featureCode as liveCode, m.backfillStatus as liveBackfill
            from BdpFeatureKnowledgeEntity k, BdpFeatureMetaEntity m
            where k.environmentId=:env and m.environmentId=k.environmentId and m.id=k.featureId
              and m.version=k.featureVersion and m.status=k.featureStatus
            """;

    @Query(CANDIDATES + " order by k.featureId")
    List<Candidate> candidates(@Param("env") Long env);

    @Query(CANDIDATES + " and lower(k.featureCode)=lower(:code)")
    Optional<Candidate> candidate(@Param("env") Long env, @Param("code") String code);

    default List<BdpFeatureKnowledgeEntity> currentEntries(Long env) {
        return candidates(env).stream().filter(Candidate::matches).map(Candidate::getEntry).toList();
    }

    default Optional<BdpFeatureKnowledgeEntity> currentEntry(Long env, String code) {
        return candidate(env, code).filter(Candidate::matches).map(Candidate::getEntry);
    }

    // Rebuild must still see stale entries and orphans.
    List<BdpFeatureKnowledgeEntity> findByEnvironmentIdOrderByFeatureIdAsc(Long environmentId);
    Optional<BdpFeatureKnowledgeEntity> findByEnvironmentIdAndFeatureCodeIgnoreCase(Long environmentId, String featureCode);
    Optional<BdpFeatureKnowledgeEntity> findByEnvironmentIdAndFeatureId(Long environmentId, Long featureId);
}
