package com.team.dating_backend.recommendation.repository;

import com.team.dating_backend.recommendation.entity.SimulationRecommendation;
import com.team.dating_backend.recommendation.enums.SimulationRecommendationStatus;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SimulationRecommendationRepository
    extends
        JpaRepository<SimulationRecommendation, Long> {

    boolean existsByOwnerUserIdAndCandidateUserId(Long ownerUserId, Long candidateUserId);

    List<SimulationRecommendation> findAllByOwnerUserIdAndStatusOrderByIdAsc(
        Long ownerUserId, SimulationRecommendationStatus status);
}
