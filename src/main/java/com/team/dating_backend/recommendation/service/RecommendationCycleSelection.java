package com.team.dating_backend.recommendation.service;

import com.team.dating_backend.recommendation.repository.RecommendationCandidatePosition;
import com.team.dating_backend.recommendation.enums.RecommendationGenerationType;
import java.util.List;

public record RecommendationCycleSelection(
    Long cycleId,
    List<RecommendationCandidatePosition> candidates,
    boolean isCycleCompleted,
    RecommendationGenerationType generationType) {

    public RecommendationCycleSelection {
        candidates = List.copyOf(candidates);
    }
}
