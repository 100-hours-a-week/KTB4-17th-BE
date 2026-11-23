package com.team.dating_backend.recommendation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.team.dating_backend.recommendation.entity.RecommendationBatch;
import com.team.dating_backend.recommendation.enums.RecommendationBatchStatus;
import com.team.dating_backend.recommendation.enums.RecommendationErrorCode;
import com.team.dating_backend.recommendation.enums.RecommendationGenerationType;
import com.team.dating_backend.recommendation.exception.RecommendationBusinessException;
import com.team.dating_backend.recommendation.repository.RecommendationBatchRepository;
import com.team.dating_backend.recommendation.repository.RecommendationCycleRepository;
import com.team.dating_backend.recommendation.repository.RecommendationItemRepository;
import com.team.dating_backend.user.entity.User;
import com.team.dating_backend.user.enums.UserStatus;
import com.team.dating_backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class RecommendationBatchTransitionServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 24, 10, 0);

    private UserRepository userRepository;
    private RecommendationBatchCreateService batchCreateService;
    private RecommendationBatchRepository batchRepository;
    private RecommendationItemRepository itemRepository;
    private RecommendationCycleRepository cycleRepository;
    private RecommendationBatchTransitionService service;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        batchCreateService = mock(RecommendationBatchCreateService.class);
        batchRepository = mock(RecommendationBatchRepository.class);
        itemRepository = mock(RecommendationItemRepository.class);
        cycleRepository = mock(RecommendationCycleRepository.class);
        service = new RecommendationBatchTransitionService(
            userRepository,
            batchCreateService,
            batchRepository,
            itemRepository,
            cycleRepository);
        User requester = mock(User.class);
        given(requester.getStatus()).willReturn(UserStatus.ACTIVE);
        given(userRepository.findByIdForUpdate(5L)).willReturn(Optional.of(requester));
    }

    @Test
    void READY_배치를_ACTIVE로_전환하고_기존_배치를_삭제한다() {
        RecommendationBatch activeBatch = batch(
            42L, 7L, RecommendationBatchStatus.ACTIVE, NOW.minusMinutes(10));
        RecommendationBatch readyBatch = batch(
            43L, 8L, RecommendationBatchStatus.READY, null);
        given(batchRepository.findByUserIdAndStatus(5L, RecommendationBatchStatus.ACTIVE))
            .willReturn(Optional.of(activeBatch));
        given(batchRepository.findByUserIdAndStatus(5L, RecommendationBatchStatus.READY))
            .willReturn(Optional.of(readyBatch));

        var response = service.transition(5L, 42L).orElseThrow();

        assertThat(response.batchId()).isEqualTo(43L);
        assertThat(readyBatch.getStatus()).isEqualTo(RecommendationBatchStatus.ACTIVE);
        assertThat(readyBatch.getActivatedAt()).isNotNull();
        verify(itemRepository).deleteAllByBatchId(42L);
        verify(batchRepository).delete(activeBatch);
        verify(batchRepository).flush();
        verify(cycleRepository).deleteById(7L);
    }

    @Test
    void READY_배치가_없으면_생성한_뒤_ACTIVE로_전환한다() {
        RecommendationBatch activeBatch = batch(
            42L, 7L, RecommendationBatchStatus.ACTIVE, NOW.minusMinutes(10));
        RecommendationBatch readyBatch = batch(
            43L, 7L, RecommendationBatchStatus.READY, null);
        given(batchRepository.findByUserIdAndStatus(5L, RecommendationBatchStatus.ACTIVE))
            .willReturn(Optional.of(activeBatch));
        given(batchRepository.findByUserIdAndStatus(5L, RecommendationBatchStatus.READY))
            .willReturn(Optional.empty(), Optional.of(readyBatch));

        assertThat(service.transition(5L, 42L)).isPresent();

        verify(batchCreateService).createReadyBatch(5L);
        assertThat(readyBatch.getStatus()).isEqualTo(RecommendationBatchStatus.ACTIVE);
        verify(cycleRepository, never()).deleteById(7L);
    }

    @Test
    void 이미_처리된_배치_전환_요청은_현재_ACTIVE를_반환한다() {
        RecommendationBatch currentActive = batch(
            43L, 8L, RecommendationBatchStatus.ACTIVE, NOW);
        given(batchRepository.findByUserIdAndStatus(5L, RecommendationBatchStatus.ACTIVE))
            .willReturn(Optional.of(currentActive));

        var response = service.transition(5L, 42L).orElseThrow();

        assertThat(response.batchId()).isEqualTo(43L);
        verifyNoInteractions(batchCreateService, itemRepository, cycleRepository);
        verify(batchRepository, never()).delete(currentActive);
    }

    @Test
    void READY_배치를_생성할_수_없으면_기존_ACTIVE를_유지한다() {
        RecommendationBatch activeBatch = batch(
            42L, 7L, RecommendationBatchStatus.ACTIVE, NOW.minusMinutes(10));
        given(batchRepository.findByUserIdAndStatus(5L, RecommendationBatchStatus.ACTIVE))
            .willReturn(Optional.of(activeBatch));
        given(batchRepository.findByUserIdAndStatus(5L, RecommendationBatchStatus.READY))
            .willReturn(Optional.empty());

        assertThat(service.transition(5L, 42L)).isEmpty();

        verify(batchCreateService).createReadyBatch(5L);
        verifyNoInteractions(itemRepository, cycleRepository);
        verify(batchRepository, never()).delete(activeBatch);
    }

    @Test
    void ACTIVE_배치가_없으면_전환할_수_없다() {
        given(batchRepository.findByUserIdAndStatus(5L, RecommendationBatchStatus.ACTIVE))
            .willReturn(Optional.empty());

        assertThatThrownBy(() -> service.transition(5L, 42L))
            .isInstanceOf(RecommendationBusinessException.class)
            .extracting("errorCode")
            .isEqualTo(RecommendationErrorCode.RESOURCE_NOT_AVAILABLE);

        verifyNoInteractions(batchCreateService, itemRepository, cycleRepository);
    }

    private RecommendationBatch batch(
        Long id,
        Long cycleId,
        RecommendationBatchStatus status,
        LocalDateTime activatedAt) {
        RecommendationBatch batch = new RecommendationBatch(
            5L,
            cycleId,
            RecommendationGenerationType.DEFAULT,
            status,
            NOW.minusMinutes(10),
            activatedAt);
        ReflectionTestUtils.setField(batch, "id", id);
        return batch;
    }
}
