package com.team.dating_backend.recommendation.repository;

import com.team.dating_backend.recommendation.entity.RecommendationCycle;
import com.team.dating_backend.recommendation.enums.RecommendationCycleStatus;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RecommendationCycleRepository extends JpaRepository<RecommendationCycle, Long> {

    Optional<RecommendationCycle> findByUserIdAndStatus(
        Long userId, RecommendationCycleStatus status);

    void deleteAllByUserId(Long userId);
}
