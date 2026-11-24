package com.team.dating_backend.recommendation.service;

import com.team.dating_backend.recommendation.entity.RecommendationItem;
import com.team.dating_backend.recommendation.entity.SimulationRecommendation;
import com.team.dating_backend.recommendation.enums.RecommendationBatchStatus;
import com.team.dating_backend.recommendation.enums.SimulationRecommendationResult;
import com.team.dating_backend.recommendation.repository.RecommendationBatchRepository;
import com.team.dating_backend.recommendation.repository.RecommendationCandidateRepository;
import com.team.dating_backend.recommendation.repository.RecommendationItemRepository;
import com.team.dating_backend.recommendation.repository.SimulationRecommendationRepository;
import com.team.dating_backend.user.enums.UserStatus;
import com.team.dating_backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SimulationRecommendationService {
    private final UserRepository users;
    private final RecommendationCandidateRepository candidates;
    private final SimulationRecommendationRepository recommendations;
    private final RecommendationBatchRepository batches;
    private final RecommendationItemRepository items;

    @Transactional
    public SimulationRecommendationResult add(Long ownerId, Long candidateId) {
        var owner = users.findByIdForUpdate(ownerId).orElse(null);
        if (owner == null || owner.getStatus() != UserStatus.ACTIVE
            || !candidates.isEligibleWithoutPreferences(ownerId, candidateId)) {
            return SimulationRecommendationResult.SKIPPED;
        }
        if (recommendations.existsByOwnerUserIdAndCandidateUserId(ownerId, candidateId)) {
            return SimulationRecommendationResult.ALREADY_APPLIED;
        }
        SimulationRecommendation recommendation = recommendations.save(
            new SimulationRecommendation(ownerId, candidateId, LocalDateTime.now()));
        batches.findByUserIdAndStatus(ownerId, RecommendationBatchStatus.READY)
            .ifPresent(batch -> includeAtEnd(recommendation, batch.getId(),
                batch.getRecommendationCycleId()));
        return SimulationRecommendationResult.APPLIED;
    }

    private void includeAtEnd(
        SimulationRecommendation recommendation,
        Long batchId,
        Long recommendationCycleId) {
        List<RecommendationItem> stored = items.findAllByRecommendationBatchId(batchId);
        int lastRank = stored.stream()
            .mapToInt(RecommendationItem::getRankingOrder)
            .max()
            .orElse(0);
        Optional<RecommendationItem> existingItem = stored.stream()
            .filter(item -> item.getCandidateUserId().equals(recommendation.getCandidateUserId()))
            .findFirst();
        if (existingItem.isPresent()) {
            existingItem.orElseThrow().markSimulationRequested();
        } else {
            RecommendationItem item = new RecommendationItem(
                batchId, recommendation.getCandidateUserId(), Math.incrementExact(lastRank));
            item.markSimulationRequested();
            items.save(item);
        }
        recommendation.includeIn(recommendationCycleId);
    }
}
