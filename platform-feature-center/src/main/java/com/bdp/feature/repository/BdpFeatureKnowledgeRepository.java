package com.bdp.feature.repository;

import com.bdp.feature.entity.BdpFeatureKnowledgeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface BdpFeatureKnowledgeRepository extends JpaRepository<BdpFeatureKnowledgeEntity, Long> {




    // Use one statement for both sides. The raw index methods below must
    // remain unfiltered so rebuild can repair old rows and remove orphans.
    String CURRENT = """
            select k from BdpFeatureKnowledgeEntity k
            where k.environmentId=:env and exists (
                select m.id from BdpFeatureMetaEntity m
                where m.environmentId=k.environmentId and m.id=k.featureId
                  and m.featureCode=k.featureCode and m.version=k.featureVersion
                  and m.status=k.featureStatus and m.backfillStatus=k.backfillStatus
            )
            """;

    @Query(CURRENT + " order by k.featureId")
    List<BdpFeatureKnowledgeEntity> currentEntries(@Param("env") Long env);

    @Query(CURRENT + " and lower(k.featureCode)=lower(:code)")
    Optional<BdpFeatureKnowledgeEntity> currentEntry(@Param("env") Long env,@Param("code") String code);

    List<BdpFeatureKnowledgeEntity> findByEnvironmentIdOrderByFeatureIdAsc(Long environmentId);
    Optional<BdpFeatureKnowledgeEntity> findByEnvironmentIdAndFeatureCodeIgnoreCase(Long environmentId, String featureCode);
    Optional<BdpFeatureKnowledgeEntity> findByEnvironmentIdAndFeatureId(Long environmentId, Long featureId);
}
