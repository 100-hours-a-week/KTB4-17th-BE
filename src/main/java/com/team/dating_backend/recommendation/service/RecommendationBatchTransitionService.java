package com.team.dating_backend.recommendation.service;

import com.team.dating_backend.recommendation.dto.response.RecommendationBatchTransitionResponse;
import com.team.dating_backend.recommendation.entity.RecommendationBatch;
import com.team.dating_backend.recommendation.enums.RecommendationBatchStatus;
import com.team.dating_backend.recommendation.enums.RecommendationErrorCode;
import com.team.dating_backend.recommendation.exception.RecommendationBusinessException;
import com.team.dating_backend.recommendation.repository.RecommendationBatchRepository;
import com.team.dating_backend.recommendation.repository.RecommendationCycleRepository;
import com.team.dating_backend.recommendation.repository.RecommendationItemRepository;
import com.team.dating_backend.user.entity.User;
import com.team.dating_backend.user.enums.UserStatus;
import com.team.dating_backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RecommendationBatchTransitionService {

    private final UserRepository userRepository;
    private final RecommendationBatchCreateService recommendationBatchCreateService;
    private final RecommendationBatchRepository recommendationBatchRepository;
    private final RecommendationItemRepository recommendationItemRepository;
    private final RecommendationCycleRepository recommendationCycleRepository;

    @Transactional
    public Optional<RecommendationBatchTransitionResponse> transition(
        Long requesterUserId,
        Long expectedActiveBatchId) {
        activeRequesterForUpdate(requesterUserId);
        RecommendationBatch activeBatch = recommendationBatchRepository
            .findByUserIdAndStatus(requesterUserId, RecommendationBatchStatus.ACTIVE)
            .orElseThrow(() -> new RecommendationBusinessException(
                RecommendationErrorCode.RESOURCE_NOT_AVAILABLE));
        if (!activeBatch.getId().equals(expectedActiveBatchId)) {
            return Optional.of(response(activeBatch));
        }

        Optional<RecommendationBatch> readyBatch = recommendationBatchRepository
            .findByUserIdAndStatus(requesterUserId, RecommendationBatchStatus.READY);
        if (readyBatch.isEmpty()) {
            recommendationBatchCreateService.createReadyBatch(requesterUserId);
            readyBatch = recommendationBatchRepository
                .findByUserIdAndStatus(requesterUserId, RecommendationBatchStatus.READY);
        }
        if (readyBatch.isEmpty()) {
            return Optional.empty();
        }

        RecommendationBatch nextActiveBatch = readyBatch.orElseThrow();
        Long previousCycleId = activeBatch.getRecommendationCycleId();
        recommendationItemRepository.deleteAllByBatchId(activeBatch.getId());
        recommendationBatchRepository.delete(activeBatch);
        recommendationBatchRepository.flush();
        nextActiveBatch.activate(LocalDateTime.now());
        deletePreviousCycleIfUnreferenced(
            previousCycleId, nextActiveBatch.getRecommendationCycleId());
        return Optional.of(response(nextActiveBatch));
    }

    private void deletePreviousCycleIfUnreferenced(Long previousCycleId, Long nextCycleId) {
        if (!Objects.equals(previousCycleId, nextCycleId)
            && !recommendationBatchRepository.existsByRecommendationCycleId(previousCycleId)) {
            recommendationCycleRepository.deleteById(previousCycleId);
        }
    }

    private User activeRequesterForUpdate(Long requesterUserId) {
        User requester = userRepository.findByIdForUpdate(requesterUserId)
            .orElseThrow(() -> new RecommendationBusinessException(
                RecommendationErrorCode.REQUESTER_NOT_ACTIVE));
        if (requester.getStatus() != UserStatus.ACTIVE) {
            throw new RecommendationBusinessException(RecommendationErrorCode.REQUESTER_NOT_ACTIVE);
        }
        return requester;
    }

    private RecommendationBatchTransitionResponse response(RecommendationBatch batch) {
        return new RecommendationBatchTransitionResponse(batch.getId());
    }
}
