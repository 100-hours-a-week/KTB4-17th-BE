package com.team.dating_backend.recommendation.repository;

import com.team.dating_backend.recommendation.entity.RecommendationBatch;
import com.team.dating_backend.recommendation.enums.RecommendationBatchStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RecommendationBatchRepository extends JpaRepository<RecommendationBatch, Long> {

    Optional<RecommendationBatch> findByUserIdAndStatus(
        Long userId, RecommendationBatchStatus status);

    List<RecommendationBatch> findAllByUserId(Long userId);

    boolean existsByRecommendationCycleId(Long recommendationCycleId);
}
