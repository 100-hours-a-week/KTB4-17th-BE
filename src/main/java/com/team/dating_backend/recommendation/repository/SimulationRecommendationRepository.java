package com.team.dating_backend.recommendation.repository;

import com.team.dating_backend.recommendation.entity.SimulationRecommendation;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SimulationRecommendationRepository
    extends
        JpaRepository<SimulationRecommendation, Long> {

    boolean existsByOwnerUserIdAndCandidateUserId(Long ownerUserId, Long candidateUserId);
}
