package com.team.dating_backend.recommendation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.team.dating_backend.profile.entity.Profile;
import com.team.dating_backend.recommendation.dto.request.RecommendationPreferenceSaveRequest;
import com.team.dating_backend.recommendation.entity.RecommendationBatch;
import com.team.dating_backend.recommendation.entity.RecommendationCycle;
import com.team.dating_backend.recommendation.entity.RecommendationItem;
import com.team.dating_backend.recommendation.entity.SimulationRecommendation;
import com.team.dating_backend.recommendation.enums.RecommendationBatchStatus;
import com.team.dating_backend.recommendation.enums.RecommendationCycleStatus;
import com.team.dating_backend.recommendation.enums.SimulationRecommendationStatus;
import com.team.dating_backend.recommendation.repository.RecommendationBatchRepository;
import com.team.dating_backend.recommendation.repository.RecommendationCycleRepository;
import com.team.dating_backend.recommendation.repository.RecommendationItemBulkRepository;
import com.team.dating_backend.recommendation.repository.RecommendationItemRepository;
import com.team.dating_backend.recommendation.repository.SimulationRecommendationRepository;
import com.team.dating_backend.user.entity.User;
import com.team.dating_backend.user.enums.Gender;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import jakarta.persistence.EntityManager;

@DataJpaTest(
    properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
    }
)
@Import(
    {
        RecommendationBatchCreateService.class,
        RecommendationBatchTransitionService.class,
        RecommendationCycleSelectionService.class,
        RecommendationPreferenceService.class,
        RecommendationItemBulkRepository.class
    }
)
@Testcontainers(disabledWithoutDocker = true)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RecommendationBatchCreateServiceIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 23, 10, 0);

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    private RecommendationBatchCreateService service;

    @Autowired
    private RecommendationBatchTransitionService transitionService;

    @Autowired
    private RecommendationPreferenceService preferenceService;

    @Autowired
    private RecommendationBatchRepository batchRepository;

    @MockitoSpyBean
    private RecommendationItemRepository itemRepository;

    @MockitoSpyBean
    private RecommendationItemBulkRepository itemBulkRepository;

    @MockitoSpyBean
    private RecommendationCycleRepository cycleRepository;

    @Autowired
    private SimulationRecommendationRepository simulationRecommendationRepository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM simulation_recommendations");
        jdbc.update("DELETE FROM recommendation_items");
        jdbc.update("DELETE FROM recommendation_batches");
        jdbc.update("DELETE FROM recommendation_cycles");
        jdbc.update("DELETE FROM recommendation_preferences");
        jdbc.update("DELETE FROM profiles");
        jdbc.update("DELETE FROM users");
    }

    @Test
    void 적합한_후보가_300명을_초과해도_300명까지만_ACTIVE_배치에_저장한다() {
        Fixture fixture = candidates(305);

        service.createRecommendationBatch(fixture.requesterUserId()).orElseThrow();

        RecommendationBatch batch = batchRepository.findByUserIdAndStatus(
            fixture.requesterUserId(), RecommendationBatchStatus.ACTIVE).orElseThrow();
        List<RecommendationItem> items = itemRepository
            .findAllByRecommendationBatchId(batch.getId());
        RecommendationCycle cycle = cycleRepository.findById(fixture.cycleId()).orElseThrow();
        assertThat(items).hasSize(300);
        assertThat(items).extracting(RecommendationItem::getCandidateUserId)
            .containsExactlyInAnyOrderElementsOf(fixture.candidateUserIds().subList(0, 300));
        assertThat(items).extracting(RecommendationItem::getRankingOrder)
            .containsExactlyInAnyOrderElementsOf(
                java.util.stream.IntStream.rangeClosed(1, 300).boxed().toList());
        assertThat(cycle.getCursorRandomKey()).isEqualTo(300L);
    }

    @Test
    void 아이템_저장에_실패하면_배치와_사이클_조회_위치를_함께_롤백한다() {
        Fixture fixture = candidates(2);
        simulationCandidate(fixture.requesterUserId(), 20_000L);
        doThrow(new IllegalStateException()).when(itemBulkRepository).saveAll(any());

        assertThatThrownBy(() -> service.createRecommendationBatch(fixture.requesterUserId()))
            .isInstanceOf(IllegalStateException.class);

        assertThat(batchRepository.count()).isZero();
        assertThat(itemRepository.count()).isZero();
        RecommendationCycle cycle = cycleRepository.findById(fixture.cycleId()).orElseThrow();
        assertThat(cycle.getCursorRandomKey()).isZero();
        assertThat(cycle.getCursorUserId()).isZero();
        assertThat(cycle.isWrapped()).isFalse();
        assertThat(cycle.getStatus()).isEqualTo(RecommendationCycleStatus.ACTIVE);
        assertThat(cycle.getCompletedAt()).isNull();
        assertThat(simulationRecommendationRepository.findAll()).singleElement()
            .extracting(SimulationRecommendation::getStatus)
            .isEqualTo(SimulationRecommendationStatus.PENDING);
    }

    @Test
    void 새_READY_배치를_생성할_때_대기_중인_AI_후보를_마지막_순위에_편입한다() {
        Fixture fixture = candidates(600);
        service.createRecommendationBatch(fixture.requesterUserId()).orElseThrow();
        Long firstAiCandidate = simulationCandidate(fixture.requesterUserId(), 20_001L);
        Long secondAiCandidate = simulationCandidate(fixture.requesterUserId(), 20_002L);

        Long readyBatchId = service.createReadyBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();

        List<RecommendationItem> stored = itemRepository
            .findAllByRecommendationBatchId(readyBatchId).stream()
            .sorted(Comparator.comparingInt(RecommendationItem::getRankingOrder))
            .toList();
        assertThat(stored).hasSize(302);
        assertThat(stored.subList(300, 302))
            .extracting(RecommendationItem::getCandidateUserId)
            .containsExactly(firstAiCandidate, secondAiCandidate);
        RecommendationBatch readyBatch = batchRepository.findById(readyBatchId).orElseThrow();
        assertThat(simulationRecommendationRepository.findAll())
            .allSatisfy(recommendation -> {
                assertThat(recommendation.getStatus())
                    .isEqualTo(SimulationRecommendationStatus.INCLUDED);
                assertThat(recommendation.getRecommendationCycleId())
                    .isEqualTo(readyBatch.getRecommendationCycleId());
            });
    }

    @Test
    void 일반_후보가_없어도_대기_중인_AI_후보로_ACTIVE_배치를_생성한다() {
        Fixture fixture = candidates(0);
        Long aiCandidate = simulationCandidate(fixture.requesterUserId(), 20_001L);

        Long activeBatchId = service.createRecommendationBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();

        assertThat(itemRepository.findAllByRecommendationBatchId(activeBatchId))
            .singleElement()
            .satisfies(item -> {
                assertThat(item.getCandidateUserId()).isEqualTo(aiCandidate);
                assertThat(item.getRankingOrder()).isEqualTo(1);
            });
        assertThat(simulationRecommendationRepository.findAll()).singleElement()
            .satisfies(recommendation -> {
                assertThat(recommendation.getStatus())
                    .isEqualTo(SimulationRecommendationStatus.INCLUDED);
                assertThat(recommendation.getRecommendationCycleId()).isEqualTo(
                    batchRepository.findById(activeBatchId).orElseThrow().getRecommendationCycleId());
            });
    }

    @Test
    void READY_배치를_생성해도_기존_ACTIVE_배치는_유지한다() {
        Fixture fixture = candidates(305);
        Long activeBatchId = service.createRecommendationBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();

        Long readyBatchId = service.createReadyBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();
        Long repeatedReadyBatchId = service.createReadyBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();

        RecommendationBatch activeBatch = batchRepository.findById(activeBatchId).orElseThrow();
        RecommendationBatch readyBatch = batchRepository.findById(readyBatchId).orElseThrow();
        assertThat(repeatedReadyBatchId).isEqualTo(readyBatchId);
        assertThat(activeBatch.getStatus()).isEqualTo(RecommendationBatchStatus.ACTIVE);
        assertThat(activeBatch.getActivatedAt()).isNotNull();
        assertThat(readyBatch.getStatus()).isEqualTo(RecommendationBatchStatus.READY);
        assertThat(readyBatch.getActivatedAt()).isNull();
        assertThat(batchRepository.count()).isEqualTo(2);
        assertThat(itemRepository.findAllByRecommendationBatchId(activeBatchId)).hasSize(300);
        assertThat(itemRepository.findAllByRecommendationBatchId(readyBatchId)).hasSize(5);
        assertThat(itemRepository.count()).isEqualTo(305);
    }

    @Test
    void READY_배치_저장에_실패하면_기존_ACTIVE_배치와_사이클_커서를_유지한다() {
        Fixture fixture = candidates(305);
        Long activeBatchId = service.createRecommendationBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();
        doThrow(new IllegalStateException()).when(itemBulkRepository).saveAll(any());

        assertThatThrownBy(() -> service.createReadyBatch(fixture.requesterUserId()))
            .isInstanceOf(IllegalStateException.class);

        assertThat(batchRepository.findByUserIdAndStatus(
            fixture.requesterUserId(), RecommendationBatchStatus.ACTIVE))
            .get()
            .extracting(RecommendationBatch::getId)
            .isEqualTo(activeBatchId);
        assertThat(batchRepository.findByUserIdAndStatus(
            fixture.requesterUserId(), RecommendationBatchStatus.READY)).isEmpty();
        RecommendationCycle cycle = cycleRepository.findById(fixture.cycleId()).orElseThrow();
        assertThat(cycle.getCursorRandomKey()).isEqualTo(300L);
        assertThat(cycle.getCursorUserId()).isEqualTo(fixture.candidateUserIds().get(299));
        assertThat(cycle.isWrapped()).isFalse();
        assertThat(cycle.getStatus()).isEqualTo(RecommendationCycleStatus.ACTIVE);
    }

    @Test
    void 선호_조건이_변경되면_기존_ACTIVE와_READY를_삭제하고_새_ACTIVE를_생성한다() {
        Fixture fixture = candidates(305);
        Long excludedCandidateId = fixture.candidateUserIds().getFirst();
        jdbc.update("UPDATE profiles SET height = 180 WHERE user_id = ?", excludedCandidateId);
        Long previousActiveBatchId = service.createRecommendationBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();
        Long previousReadyBatchId = service.createReadyBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();

        preferenceService.savePreferences(fixture.requesterUserId(), preferenceWithMaxHeight(170));
        Long recreatedBatchId = batchRepository.findByUserIdAndStatus(
            fixture.requesterUserId(), RecommendationBatchStatus.ACTIVE).orElseThrow().getId();

        assertThat(recreatedBatchId)
            .isNotEqualTo(previousActiveBatchId)
            .isNotEqualTo(previousReadyBatchId);
        assertThat(batchRepository.findById(previousActiveBatchId)).isEmpty();
        assertThat(batchRepository.findById(previousReadyBatchId)).isEmpty();
        assertThat(batchRepository.findByUserIdAndStatus(
            fixture.requesterUserId(), RecommendationBatchStatus.READY)).isEmpty();
        assertThat(itemRepository.findAllByRecommendationBatchId(recreatedBatchId))
            .hasSize(300)
            .extracting(RecommendationItem::getCandidateUserId)
            .doesNotContain(excludedCandidateId);
        assertThat(cycleRepository.findById(fixture.cycleId())).isEmpty();
        assertThat(batchRepository.count()).isOne();
        assertThat(cycleRepository.count()).isOne();
    }

    @Test
    void 선호_조건에_맞는_새_배치_저장에_실패하면_기존_배치와_사이클을_유지한다() {
        Fixture fixture = candidates(305);
        Long activeBatchId = service.createRecommendationBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();
        Long readyBatchId = service.createReadyBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();
        doThrow(new IllegalStateException()).when(itemBulkRepository).saveAll(any());

        assertThatThrownBy(() -> preferenceService.savePreferences(
            fixture.requesterUserId(), preferenceWithMaxHeight(170)))
            .isInstanceOf(IllegalStateException.class);

        assertThat(batchRepository.findByUserIdAndStatus(
            fixture.requesterUserId(), RecommendationBatchStatus.ACTIVE))
            .get()
            .extracting(RecommendationBatch::getId)
            .isEqualTo(activeBatchId);
        assertThat(batchRepository.findByUserIdAndStatus(
            fixture.requesterUserId(), RecommendationBatchStatus.READY))
            .get()
            .extracting(RecommendationBatch::getId)
            .isEqualTo(readyBatchId);
        assertThat(itemRepository.count()).isEqualTo(305);
        assertThat(cycleRepository.findById(fixture.cycleId())).isPresent();
        assertThat(cycleRepository.count()).isOne();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM recommendation_preferences WHERE user_id = ?",
            Long.class, fixture.requesterUserId())).isZero();
    }

    @Test
    void READY_배치를_동시에_요청해도_하나만_생성한다() throws Exception {
        Fixture fixture = candidates(305);
        service.createRecommendationBatch(fixture.requesterUserId()).orElseThrow();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Long> first = executor.submit(() -> {
                start.await();
                return service.createReadyBatch(fixture.requesterUserId())
                    .orElseThrow()
                    .batchId();
            });
            Future<Long> second = executor.submit(() -> {
                start.await();
                return service.createReadyBatch(fixture.requesterUserId())
                    .orElseThrow()
                    .batchId();
            });

            start.countDown();
            assertThat(first.get()).isEqualTo(second.get());
        } finally {
            executor.shutdownNow();
        }

        assertThat(batchRepository.findByUserIdAndStatus(
            fixture.requesterUserId(), RecommendationBatchStatus.READY)).isPresent();
        assertThat(batchRepository.count()).isEqualTo(2);
        assertThat(itemRepository.count()).isEqualTo(305);
    }

    @Test
    void READY를_ACTIVE로_전환하고_기존_배치와_이전_사이클을_삭제한다() {
        Fixture fixture = candidates(300);
        Long activeBatchId = service.createRecommendationBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();
        Long readyBatchId = service.createReadyBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();
        RecommendationBatch readyBatch = batchRepository.findById(readyBatchId).orElseThrow();
        Long nextCycleId = readyBatch.getRecommendationCycleId();
        assertThat(nextCycleId).isNotEqualTo(fixture.cycleId());

        var response = transitionService.transition(
            fixture.requesterUserId(), activeBatchId).orElseThrow();

        assertThat(response.batchId()).isEqualTo(readyBatchId);
        assertThat(batchRepository.findById(activeBatchId)).isEmpty();
        assertThat(itemRepository.findAllByRecommendationBatchId(activeBatchId)).isEmpty();
        assertThat(batchRepository.findByUserIdAndStatus(
            fixture.requesterUserId(), RecommendationBatchStatus.ACTIVE))
            .get()
            .extracting(RecommendationBatch::getId)
            .isEqualTo(readyBatchId);
        assertThat(itemRepository.findAllByRecommendationBatchId(readyBatchId)).hasSize(300);
        assertThat(cycleRepository.findById(fixture.cycleId())).isEmpty();
        assertThat(cycleRepository.findById(nextCycleId)).isPresent();
        assertThat(batchRepository.count()).isOne();
    }

    @Test
    void 같은_ACTIVE의_전환을_동시에_요청해도_배치는_한번만_교체한다() throws Exception {
        Fixture fixture = candidates(305);
        Long activeBatchId = service.createRecommendationBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();
        Long readyBatchId = service.createReadyBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Long> first = executor.submit(() -> {
                start.await();
                return transitionService.transition(fixture.requesterUserId(), activeBatchId)
                    .orElseThrow()
                    .batchId();
            });
            Future<Long> second = executor.submit(() -> {
                start.await();
                return transitionService.transition(fixture.requesterUserId(), activeBatchId)
                    .orElseThrow()
                    .batchId();
            });

            start.countDown();
            assertThat(first.get()).isEqualTo(readyBatchId);
            assertThat(second.get()).isEqualTo(readyBatchId);
        } finally {
            executor.shutdownNow();
        }

        assertThat(batchRepository.count()).isOne();
        assertThat(itemRepository.count()).isEqualTo(5);
    }

    @Test
    void 전환_중_실패하면_기존_ACTIVE와_READY를_유지한다() {
        Fixture fixture = candidates(300);
        Long activeBatchId = service.createRecommendationBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();
        Long readyBatchId = service.createReadyBatch(fixture.requesterUserId())
            .orElseThrow()
            .batchId();
        doThrow(new IllegalStateException()).when(cycleRepository)
            .deleteById(fixture.cycleId());

        assertThatThrownBy(() -> transitionService.transition(
            fixture.requesterUserId(), activeBatchId))
            .isInstanceOf(IllegalStateException.class);

        assertThat(batchRepository.findByUserIdAndStatus(
            fixture.requesterUserId(), RecommendationBatchStatus.ACTIVE))
            .get()
            .extracting(RecommendationBatch::getId)
            .isEqualTo(activeBatchId);
        assertThat(batchRepository.findByUserIdAndStatus(
            fixture.requesterUserId(), RecommendationBatchStatus.READY))
            .get()
            .extracting(RecommendationBatch::getId)
            .isEqualTo(readyBatchId);
        assertThat(itemRepository.count()).isEqualTo(600);
        assertThat(cycleRepository.findById(fixture.cycleId())).isPresent();
    }

    private Fixture candidates(int count) {
        return transactions.execute(status -> {
            User requester = activeUser(Gender.MALE, 10_000L);
            RecommendationCycle cycle = new RecommendationCycle(
                requester.getId(), 0L, 0L, NOW);
            entityManager.persist(cycle);
            List<Long> candidateUserIds = new ArrayList<>(count);
            for (int index = 1; index <= count; index++) {
                User candidate = activeUser(Gender.FEMALE, index);
                Profile profile = new Profile(candidate);
                profile.updateProfile(null, "후보" + index, (short) 170,
                    null, null, null, null, null, null, null);
                entityManager.persist(profile);
                candidateUserIds.add(candidate.getId());
            }
            entityManager.flush();
            return new Fixture(requester.getId(), cycle.getId(), List.copyOf(candidateUserIds));
        });
    }

    private User activeUser(Gender gender, long randomKey) {
        User user = User.create("회원", LocalDate.of(1996, 1, 1), gender, NOW);
        user.activate(NOW);
        ReflectionTestUtils.setField(user, "recommendationRandomKey", randomKey);
        entityManager.persist(user);
        return user;
    }

    private Long simulationCandidate(Long requesterUserId, long randomKey) {
        return transactions.execute(status -> {
            User candidate = activeUser(Gender.MALE, randomKey);
            Profile profile = new Profile(candidate);
            profile.updateProfile(null, "AI후보" + randomKey, (short) 170,
                null, null, null, null, null, null, null);
            entityManager.persist(profile);
            entityManager.persist(new SimulationRecommendation(
                requesterUserId, candidate.getId(), NOW));
            entityManager.flush();
            return candidate.getId();
        });
    }

    private RecommendationPreferenceSaveRequest preferenceWithMaxHeight(int maxHeight) {
        return new RecommendationPreferenceSaveRequest(
            null, null, null, maxHeight, List.of(), List.of(), List.of());
    }

    private record Fixture(
        Long requesterUserId,
        Long cycleId,
        List<Long> candidateUserIds) {}
}
