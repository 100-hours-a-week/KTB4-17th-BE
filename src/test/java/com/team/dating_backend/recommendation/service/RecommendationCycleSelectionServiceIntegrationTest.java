package com.team.dating_backend.recommendation.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.team.dating_backend.profile.entity.Profile;
import com.team.dating_backend.profile.repository.ProfileRepository;
import com.team.dating_backend.recommendation.entity.RecommendationCycle;
import com.team.dating_backend.recommendation.enums.RecommendationCycleStatus;
import com.team.dating_backend.recommendation.repository.RecommendationCandidatePosition;
import com.team.dating_backend.recommendation.repository.RecommendationCycleRepository;
import com.team.dating_backend.user.entity.User;
import com.team.dating_backend.user.enums.Gender;
import com.team.dating_backend.user.repository.UserRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@DataJpaTest(
    properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
    }
)
@Import(RecommendationCycleSelectionService.class)
@Testcontainers(disabledWithoutDocker = true)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RecommendationCycleSelectionServiceIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 21, 10, 0);

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    private RecommendationCycleSelectionService service;

    @Autowired
    private RecommendationCycleRepository cycleRepository;

    @Autowired
    private ProfileRepository profileRepository;

    @Autowired
    private UserRepository userRepository;

    @BeforeEach
    void setUp() {
        profileRepository.deleteAll();
        cycleRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void 추천_후보를_조회하면_마지막_후보_위치를_다음_조회_위치로_저장한다() {
        User requester = activeUser(Gender.MALE, 900L);
        candidate(200L);
        candidate(300L);
        candidate(400L);
        RecommendationCycle cycle = cycle(requester.getId(), 100L, 0L);

        RecommendationCycleSelection selection = service.selectCandidates(requester.getId(), 2);

        assertThat(selection.candidates())
            .extracting(RecommendationCandidatePosition::randomKey)
            .containsExactly(200L, 300L);
        RecommendationCycle stored = cycleRepository.findById(cycle.getId()).orElseThrow();
        assertThat(stored.getCursorRandomKey()).isEqualTo(300L);
        assertThat(stored.isWrapped()).isFalse();
        assertThat(stored.getStatus()).isEqualTo(RecommendationCycleStatus.ACTIVE);
    }

    @Test
    void 랜덤_순서의_끝에_도달하면_처음부터_이어서_조회하고_모든_후보를_보면_완료_처리한다() {
        User requester = activeUser(Gender.MALE, 900L);
        candidate(100L);
        candidate(200L);
        candidate(225L);
        candidate(300L);
        candidate(400L);
        RecommendationCycle cycle = cycle(requester.getId(), 250L, 0L);
        cycle.moveCursorTo(350L, 0L);
        cycleRepository.saveAndFlush(cycle);

        RecommendationCycleSelection wrapped = service.selectCandidates(requester.getId(), 2);
        RecommendationCycleSelection completed = service.selectCandidates(requester.getId(), 3);

        assertThat(wrapped.candidates())
            .extracting(RecommendationCandidatePosition::randomKey)
            .containsExactly(400L, 100L);
        assertThat(completed.candidates())
            .extracting(RecommendationCandidatePosition::randomKey)
            .containsExactly(200L, 225L);
        assertThat(completed.isCycleCompleted()).isTrue();
        RecommendationCycle stored = cycleRepository.findById(cycle.getId()).orElseThrow();
        assertThat(stored.isWrapped()).isTrue();
        assertThat(stored.getCursorRandomKey()).isEqualTo(225L);
        assertThat(stored.getStatus()).isEqualTo(RecommendationCycleStatus.COMPLETED);
        assertThat(stored.getCompletedAt()).isNotNull();
    }

    @Test
    void 동시에_발생한_동일_사용자의_추천_요청은_후보를_중복해서_반환하지_않는다()
        throws Exception {
        User requester = activeUser(Gender.MALE, 900L);
        candidate(100L);
        candidate(200L);
        candidate(300L);
        candidate(400L);
        cycle(requester.getId(), 0L, 0L);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try (var callers = Executors.newFixedThreadPool(2)) {
            List<CompletableFuture<RecommendationCycleSelection>> requests = List.of(
                selectAsync(callers, requester.getId(), ready, start),
                selectAsync(callers, requester.getId(), ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<RecommendationCycleSelection> selections = requests.stream()
                .map(request -> request.orTimeout(10, TimeUnit.SECONDS).join())
                .toList();

            assertThat(selections.get(0).candidates())
                .doesNotContainAnyElementsOf(selections.get(1).candidates());
            assertThat(selections).flatExtracting(RecommendationCycleSelection::candidates)
                .extracting(RecommendationCandidatePosition::randomKey)
                .containsExactlyInAnyOrder(100L, 200L, 300L, 400L);
        }
    }

    private CompletableFuture<RecommendationCycleSelection> selectAsync(
        java.util.concurrent.Executor executor,
        Long requesterUserId,
        CountDownLatch ready,
        CountDownLatch start) {
        return CompletableFuture.supplyAsync(() -> {
            ready.countDown();
            await(start);
            return service.selectCandidates(requesterUserId, 2);
        }, executor);
    }

    private RecommendationCycle cycle(Long requesterUserId, long startRandomKey, long startUserId) {
        return cycleRepository.saveAndFlush(new RecommendationCycle(
            requesterUserId, startRandomKey, startUserId, NOW));
    }

    private User candidate(long randomKey) {
        User user = activeUser(Gender.FEMALE, randomKey);
        Profile profile = new Profile(user);
        profile.updateProfile(null, "후보" + randomKey, (short) 170, null, null, null,
            null, null, null, null);
        profileRepository.saveAndFlush(profile);
        return user;
    }

    private User activeUser(Gender gender, long randomKey) {
        User user = User.create(
            "회원", LocalDate.of(1996, 1, 1), gender, NOW);
        user.activate(NOW);
        ReflectionTestUtils.setField(user, "recommendationRandomKey", randomKey);
        return userRepository.saveAndFlush(user);
    }

    private void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }
}
