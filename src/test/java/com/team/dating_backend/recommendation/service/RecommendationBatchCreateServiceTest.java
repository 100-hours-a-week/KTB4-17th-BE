package com.team.dating_backend.recommendation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.team.dating_backend.recommendation.entity.RecommendationBatch;
import com.team.dating_backend.recommendation.entity.RecommendationItem;
import com.team.dating_backend.recommendation.enums.RecommendationBatchStatus;
import com.team.dating_backend.recommendation.enums.RecommendationErrorCode;
import com.team.dating_backend.recommendation.enums.RecommendationGenerationType;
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
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class RecommendationBatchCreateServiceTest {

    private UserRepository userRepository;
    private RecommendationCycleSelectionService cycleSelectionService;
    private RecommendationBatchRepository recommendationBatchRepository;
    private RecommendationItemBulkRepository recommendationItemBulkRepository;
    private RecommendationItemRepository recommendationItemRepository;
    private RecommendationCycleRepository recommendationCycleRepository;
    private RecommendationCandidateRepository recommendationCandidateRepository;
    private SimulationRecommendationRepository simulationRecommendationRepository;
    private RecommendationBatchCreateService service;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        cycleSelectionService = mock(RecommendationCycleSelectionService.class);
        recommendationBatchRepository = mock(RecommendationBatchRepository.class);
        recommendationItemBulkRepository = mock(RecommendationItemBulkRepository.class);
        recommendationItemRepository = mock(RecommendationItemRepository.class);
        recommendationCycleRepository = mock(RecommendationCycleRepository.class);
        recommendationCandidateRepository = mock(RecommendationCandidateRepository.class);
        simulationRecommendationRepository = mock(SimulationRecommendationRepository.class);
        service = new RecommendationBatchCreateService(
            userRepository,
            cycleSelectionService,
            recommendationBatchRepository,
            recommendationItemBulkRepository,
            recommendationItemRepository,
            recommendationCycleRepository,
            recommendationCandidateRepository,
            simulationRecommendationRepository);
        given(recommendationBatchRepository.save(any(RecommendationBatch.class))).willAnswer(
            invocation -> {
                RecommendationBatch batch = invocation.getArgument(0);
                ReflectionTestUtils.setField(batch, "id", 42L);
                return batch;
            });
    }

    @Test
    void 선택한_후보로_ACTIVE_배치를_생성하고_아이템에_노출_순서를_부여한다() {
        givenActiveRequester();
        given(cycleSelectionService.selectCandidates(5L, 300)).willReturn(selection(
            List.of(position(2L, 100L), position(9L, 200L), position(11L, 300L)),
            true,
            RecommendationGenerationType.PREFERENCE));

        var response = service.createRecommendationBatch(5L).orElseThrow();

        ArgumentCaptor<RecommendationBatch> batchCaptor = ArgumentCaptor.forClass(
            RecommendationBatch.class);
        verify(recommendationBatchRepository).save(batchCaptor.capture());
        RecommendationBatch batch = batchCaptor.getValue();
        assertThat(response.batchId()).isEqualTo(42L);
        assertThat(batch.getUserId()).isEqualTo(5L);
        assertThat(batch.getRecommendationCycleId()).isEqualTo(7L);
        assertThat(batch.getGenerationType()).isEqualTo(RecommendationGenerationType.PREFERENCE);
        assertThat(batch.getStatus()).isEqualTo(RecommendationBatchStatus.ACTIVE);
        assertThat(batch.getActivatedAt()).isNotNull();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RecommendationItem>> items = ArgumentCaptor.forClass(List.class);
        verify(recommendationItemBulkRepository).saveAll(items.capture());
        assertThat(items.getValue())
            .extracting(RecommendationItem::getCandidateUserId)
            .containsExactlyInAnyOrder(2L, 9L, 11L)
            .doesNotHaveDuplicates();
        assertThat(items.getValue())
            .extracting(RecommendationItem::getRankingOrder)
            .containsExactly(1, 2, 3);
    }

    @Test
    void ACTIVE_배치가_있으면_후보를_다시_선택하거나_배치를_중복_생성하지_않는다() {
        givenActiveRequester();
        RecommendationBatch existing = mock(RecommendationBatch.class);
        given(existing.getId()).willReturn(42L);
        given(existing.getCreatedAt()).willReturn(LocalDateTime.now());
        given(recommendationBatchRepository.findByUserIdAndStatus(
            5L, RecommendationBatchStatus.ACTIVE)).willReturn(Optional.of(existing));

        assertThat(service.createRecommendationBatch(5L).orElseThrow().batchId()).isEqualTo(42L);

        verifyNoInteractions(
            cycleSelectionService, recommendationItemBulkRepository, recommendationItemRepository);
        verify(recommendationBatchRepository, never()).save(any());
    }

    @Test
    void 다음_추천_후보를_READY_배치로_저장한다() {
        givenActiveRequester();
        RecommendationBatch activeBatch = mock(RecommendationBatch.class);
        given(recommendationBatchRepository.findByUserIdAndStatus(
            5L, RecommendationBatchStatus.ACTIVE)).willReturn(Optional.of(activeBatch));
        given(cycleSelectionService.selectCandidates(5L, 300)).willReturn(selection(
            List.of(position(12L, 400L), position(14L, 500L)),
            false,
            RecommendationGenerationType.DEFAULT));

        var response = service.createReadyBatch(5L).orElseThrow();

        ArgumentCaptor<RecommendationBatch> batchCaptor = ArgumentCaptor.forClass(
            RecommendationBatch.class);
        verify(recommendationBatchRepository).save(batchCaptor.capture());
        RecommendationBatch readyBatch = batchCaptor.getValue();
        assertThat(response.batchId()).isEqualTo(42L);
        assertThat(readyBatch.getStatus()).isEqualTo(RecommendationBatchStatus.READY);
        assertThat(readyBatch.getActivatedAt()).isNull();
        assertThat(readyBatch.getRecommendationCycleId()).isEqualTo(7L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RecommendationItem>> items = ArgumentCaptor.forClass(List.class);
        verify(recommendationItemBulkRepository).saveAll(items.capture());
        assertThat(items.getValue())
            .extracting(RecommendationItem::getCandidateUserId)
            .containsExactlyInAnyOrder(12L, 14L);
        assertThat(items.getValue())
            .extracting(RecommendationItem::getRankingOrder)
            .containsExactly(1, 2);
    }

    @Test
    void 이미_READY_배치가_있으면_기존_배치를_반환한다() {
        givenActiveRequester();
        RecommendationBatch activeBatch = mock(RecommendationBatch.class);
        RecommendationBatch readyBatch = mock(RecommendationBatch.class);
        given(readyBatch.getId()).willReturn(43L);
        given(readyBatch.getCreatedAt()).willReturn(LocalDateTime.now());
        given(recommendationBatchRepository.findByUserIdAndStatus(
            5L, RecommendationBatchStatus.ACTIVE)).willReturn(Optional.of(activeBatch));
        given(recommendationBatchRepository.findByUserIdAndStatus(
            5L, RecommendationBatchStatus.READY)).willReturn(Optional.of(readyBatch));

        assertThat(service.createReadyBatch(5L).orElseThrow().batchId()).isEqualTo(43L);

        verifyNoInteractions(
            cycleSelectionService, recommendationItemBulkRepository, recommendationItemRepository);
        verify(recommendationBatchRepository, never()).save(any());
    }

    @Test
    void 현재_사이클의_후보를_모두_조회하면_새_사이클로_READY_배치를_생성한다() {
        givenActiveRequester();
        RecommendationBatch activeBatch = mock(RecommendationBatch.class);
        given(recommendationBatchRepository.findByUserIdAndStatus(
            5L, RecommendationBatchStatus.ACTIVE)).willReturn(Optional.of(activeBatch));
        given(cycleSelectionService.selectCandidates(5L, 300))
            .willReturn(
                selection(List.of(), true, RecommendationGenerationType.DEFAULT),
                selection(
                    List.of(position(12L, 400L), position(14L, 500L)),
                    false,
                    RecommendationGenerationType.DEFAULT));

        assertThat(service.createReadyBatch(5L)).isPresent();

        verify(cycleSelectionService, times(2))
            .selectCandidates(5L, 300);
        verify(recommendationBatchRepository).save(any(RecommendationBatch.class));
        verify(recommendationItemBulkRepository).saveAll(any());
    }

    @Test
    void ACTIVE_배치가_없으면_READY_배치_생성을_거부한다() {
        givenActiveRequester();

        assertThatThrownBy(() -> service.createReadyBatch(5L))
            .isInstanceOf(RecommendationBusinessException.class)
            .extracting("errorCode")
            .isEqualTo(RecommendationErrorCode.RESOURCE_NOT_AVAILABLE);

        verifyNoInteractions(
            cycleSelectionService, recommendationItemBulkRepository, recommendationItemRepository);
    }

    @Test
    void 적합한_후보가_없으면_빈_응답을_반환하고_배치를_생성하지_않는다() {
        givenActiveRequester();
        given(cycleSelectionService.selectCandidates(5L, 300)).willReturn(selection(
            List.of(), true, RecommendationGenerationType.DEFAULT));

        assertThat(service.createRecommendationBatch(5L)).isEmpty();

        verify(recommendationBatchRepository, never()).save(any());
        verifyNoInteractions(recommendationItemBulkRepository, recommendationItemRepository);
    }

    @Test
    void 비활성_회원과_존재하지_않는_회원은_배치를_만들지_못한다() {
        for (UserStatus status : new UserStatus[]{
            UserStatus.ONBOARDING, UserStatus.SUSPENDED, UserStatus.WITHDRAWN
        }) {
            User requester = mock(User.class);
            given(requester.getStatus()).willReturn(status);
            given(userRepository.findByIdForUpdate(5L)).willReturn(Optional.of(requester));
            assertRequesterNotActive();
        }
        given(userRepository.findByIdForUpdate(5L)).willReturn(Optional.empty());
        assertRequesterNotActive();
        verifyNoInteractions(
            cycleSelectionService, recommendationItemBulkRepository, recommendationItemRepository);
    }

    private void givenActiveRequester() {
        User requester = mock(User.class);
        given(requester.getStatus()).willReturn(UserStatus.ACTIVE);
        given(userRepository.findByIdForUpdate(5L)).willReturn(Optional.of(requester));
    }

    private RecommendationCycleSelection selection(
        List<RecommendationCandidatePosition> candidates,
        boolean isCycleCompleted,
        RecommendationGenerationType generationType) {
        return new RecommendationCycleSelection(
            7L, candidates, isCycleCompleted, generationType);
    }

    private RecommendationCandidatePosition position(long userId, long randomKey) {
        return new RecommendationCandidatePosition(userId, randomKey);
    }

    private void assertRequesterNotActive() {
        assertThatThrownBy(() -> service.createRecommendationBatch(5L))
            .isInstanceOf(RecommendationBusinessException.class)
            .extracting("errorCode")
            .isEqualTo(RecommendationErrorCode.REQUESTER_NOT_ACTIVE);
    }
}
