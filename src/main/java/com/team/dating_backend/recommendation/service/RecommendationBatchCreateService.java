package com.team.dating_backend.recommendation.service;

import com.team.dating_backend.recommendation.dto.response.RecommendationBatchCreateResponse;
import com.team.dating_backend.recommendation.entity.RecommendationBatch;
import com.team.dating_backend.recommendation.entity.RecommendationItem;
import com.team.dating_backend.recommendation.entity.SimulationRecommendation;
import com.team.dating_backend.recommendation.enums.RecommendationBatchStatus;
import com.team.dating_backend.recommendation.enums.RecommendationErrorCode;
import com.team.dating_backend.recommendation.enums.SimulationRecommendationStatus;
import com.team.dating_backend.recommendation.exception.RecommendationBusinessException;
import com.team.dating_backend.recommendation.repository.RecommendationBatchRepository;
import com.team.dating_backend.recommendation.repository.RecommendationCandidatePosition;
import com.team.dating_backend.recommendation.repository.RecommendationCandidateRepository;
import com.team.dating_backend.recommendation.repository.RecommendationCycleRepository;
import com.team.dating_backend.recommendation.repository.RecommendationItemBulkRepository;
import com.team.dating_backend.recommendation.repository.RecommendationItemRepository;
import com.team.dating_backend.recommendation.repository.SimulationRecommendationRepository;
import com.team.dating_backend.user.entity.User;
import com.team.dating_backend.user.enums.UserStatus;
import com.team.dating_backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RecommendationBatchCreateService {

    private static final int BATCH_SIZE = 300;

    private final UserRepository userRepository;
    private final RecommendationCycleSelectionService cycleSelectionService;
    private final RecommendationBatchRepository recommendationBatchRepository;
    private final RecommendationItemBulkRepository recommendationItemBulkRepository;
    private final RecommendationItemRepository recommendationItemRepository;
    private final RecommendationCycleRepository recommendationCycleRepository;
    private final RecommendationCandidateRepository recommendationCandidateRepository;
    private final SimulationRecommendationRepository simulationRecommendationRepository;

    @Transactional
    public Optional<RecommendationBatchCreateResponse> createRecommendationBatch(
        Long requesterUserId) {
        return createActiveBatch(requesterUserId).map(this::response);
    }

    @Transactional
    public Optional<RecommendationBatchCreateResponse> createReadyBatch(
        Long requesterUserId) {
        activeRequesterForUpdate(requesterUserId);
        recommendationBatchRepository
            .findByUserIdAndStatus(requesterUserId, RecommendationBatchStatus.ACTIVE)
            .orElseThrow(() -> new RecommendationBusinessException(
                RecommendationErrorCode.RESOURCE_NOT_AVAILABLE));
        Optional<RecommendationBatch> existingReadyBatch = recommendationBatchRepository
            .findByUserIdAndStatus(requesterUserId, RecommendationBatchStatus.READY);
        if (existingReadyBatch.isPresent()) {
            return existingReadyBatch.map(this::response);
        }

        RecommendationCycleSelection selection = cycleSelectionService
            .selectCandidates(requesterUserId, BATCH_SIZE);
        if (selection.candidates().isEmpty() && selection.isCycleCompleted()) {
            selection = cycleSelectionService.selectCandidates(requesterUserId, BATCH_SIZE);
        }
        List<SimulationRecommendation> simulationRecommendations = eligiblePendingSimulationRecommendations(
            requesterUserId);
        if (selection.candidates().isEmpty() && simulationRecommendations.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(response(saveBatch(
            requesterUserId, selection, simulationRecommendations, RecommendationBatchStatus.READY)));
    }

    private Optional<RecommendationBatch> createActiveBatch(Long requesterUserId) {
        activeRequesterForUpdate(requesterUserId);
        Optional<RecommendationBatch> existing = recommendationBatchRepository
            .findByUserIdAndStatus(requesterUserId, RecommendationBatchStatus.ACTIVE);
        if (existing.isPresent()) {
            return existing;
        }

        RecommendationCycleSelection selection = cycleSelectionService
            .selectCandidates(requesterUserId, BATCH_SIZE);
        List<SimulationRecommendation> simulationRecommendations = eligiblePendingSimulationRecommendations(
            requesterUserId);
        if (selection.candidates().isEmpty() && simulationRecommendations.isEmpty()) {
            return Optional.empty();
        }

        return Optional.of(saveBatch(
            requesterUserId, selection, simulationRecommendations, RecommendationBatchStatus.ACTIVE));
    }

    private RecommendationBatch saveBatch(
        Long requesterUserId,
        RecommendationCycleSelection selection,
        List<SimulationRecommendation> simulationRecommendations,
        RecommendationBatchStatus status) {
        LocalDateTime now = LocalDateTime.now();
        RecommendationBatch batch = recommendationBatchRepository.save(new RecommendationBatch(
            requesterUserId,
            selection.cycleId(),
            selection.generationType(),
            status,
            now,
            status == RecommendationBatchStatus.ACTIVE ? now : null));
        List<RecommendationCandidatePosition> shuffled = new ArrayList<>(selection.candidates());
        Collections.shuffle(shuffled);
        List<RecommendationItem> items = new ArrayList<>(
            shuffled.size() + simulationRecommendations.size());
        for (int index = 0; index < shuffled.size(); index++) {
            items.add(new RecommendationItem(
                batch.getId(), shuffled.get(index).userId(), index + 1));
        }
        for (SimulationRecommendation recommendation : simulationRecommendations) {
            RecommendationItem item = new RecommendationItem(
                batch.getId(), recommendation.getCandidateUserId(), items.size() + 1);
            items.add(item);
            recommendation.includeIn(selection.cycleId());
        }
        if (!items.isEmpty()) {
            recommendationItemBulkRepository.saveAll(items);
        }
        return batch;
    }

    private List<SimulationRecommendation> eligiblePendingSimulationRecommendations(
        Long requesterUserId) {
        return simulationRecommendationRepository.findAllByOwnerUserIdAndStatusOrderByIdAsc(
            requesterUserId, SimulationRecommendationStatus.PENDING).stream()
            .filter(recommendation -> recommendationCandidateRepository.isEligibleWithoutPreferences(
                requesterUserId, recommendation.getCandidateUserId()))
            .toList();
    }

    @Transactional
    public Optional<RecommendationBatchCreateResponse> recreateRecommendationBatch(
        Long requesterUserId) {
        activeRequesterForUpdate(requesterUserId);
        List<RecommendationBatch> batches = recommendationBatchRepository
            .findAllByUserId(requesterUserId);
        for (RecommendationBatch batch : batches) {
            recommendationItemRepository.deleteAllByBatchId(batch.getId());
        }
        recommendationBatchRepository.deleteAll(batches);
        recommendationBatchRepository.flush();
        recommendationCycleRepository.deleteAllByUserId(requesterUserId);
        recommendationCycleRepository.flush();
        return createActiveBatch(requesterUserId).map(this::response);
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

    private RecommendationBatchCreateResponse response(RecommendationBatch batch) {
        return new RecommendationBatchCreateResponse(batch.getId(), batch.getCreatedAt());
    }
}
