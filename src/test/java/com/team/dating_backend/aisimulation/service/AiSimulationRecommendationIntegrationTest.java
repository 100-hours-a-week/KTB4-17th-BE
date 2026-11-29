package com.team.dating_backend.aisimulation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.team.dating_backend.aisimulation.dto.event.AiSimulationRequestedEvent;
import com.team.dating_backend.aisimulation.entity.AiSimulationSession;
import com.team.dating_backend.aisimulation.enums.AiSimulationErrorCode;
import com.team.dating_backend.aisimulation.enums.AiSimulationSessionStatus;
import com.team.dating_backend.aisimulation.exception.AiSimulationBusinessException;
import com.team.dating_backend.aisimulation.kafka.AiSimulationFailureClassifier;
import com.team.dating_backend.aisimulation.kafka.AiSimulationRecommendationConsumer;
import com.team.dating_backend.aisimulation.repository.AiSimulationSessionRepository;
import com.team.dating_backend.recommendation.entity.RecommendationBatch;
import com.team.dating_backend.recommendation.entity.RecommendationCycle;
import com.team.dating_backend.recommendation.entity.RecommendationItem;
import com.team.dating_backend.recommendation.enums.RecommendationBatchStatus;
import com.team.dating_backend.recommendation.enums.RecommendationGenerationType;
import com.team.dating_backend.recommendation.enums.SimulationRecommendationResult;
import com.team.dating_backend.recommendation.enums.SimulationRecommendationStatus;
import com.team.dating_backend.recommendation.repository.RecommendationBatchRepository;
import com.team.dating_backend.recommendation.repository.RecommendationCycleRepository;
import com.team.dating_backend.recommendation.repository.RecommendationItemRepository;
import com.team.dating_backend.recommendation.repository.SimulationRecommendationRepository;
import com.team.dating_backend.recommendation.service.SimulationRecommendationService;
import com.team.dating_backend.user.entity.User;
import com.team.dating_backend.user.enums.Gender;
import com.team.dating_backend.user.repository.UserRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@DataJpaTest(
    showSql = false, properties = {
        "spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"
    }
)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(
    {AiSimulationRecommendationConsumer.class, AiSimulationRecommendationService.class,
        SimulationRecommendationService.class, AiSimulationFailureClassifier.class}
)
@Testcontainers
@Timeout(30)
class AiSimulationRecommendationIntegrationTest {

    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 11, 7, 10, 5);

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    private AiSimulationRecommendationConsumer consumer;
    @Autowired
    private AiSimulationRecommendationService service;
    @Autowired
    private SimulationRecommendationRepository recommendations;
    @Autowired
    private RecommendationBatchRepository batches;
    @Autowired
    private RecommendationCycleRepository cycles;
    @Autowired
    private RecommendationItemRepository items;
    @Autowired
    private AiSimulationSessionRepository sessions;
    @Autowired
    private UserRepository users;
    @Autowired
    private JdbcTemplate jdbc;

    private Long requester;
    private Long target;
    private Long sessionId;

    @BeforeEach
    void setUp() {
        for (String table : List.of("simulation_recommendations", "recommendation_items",
            "recommendation_batches", "recommendation_cycles", "recommendation_passes",
            "user_blocks", "likes", "matches", "profiles", "ai_simulation_sessions", "users")) {
            jdbc.update("DELETE FROM " + table);
        }
        requester = user("요청자");
        target = user("상대방");
        jdbc.update("""
            INSERT INTO profiles (user_id, nickname, created_at, updated_at)
            VALUES (?, '요청자', NOW(6), NOW(6))
            """, requester);
        sessionId = sessions.saveAndFlush(new AiSimulationSession(requester, target, CREATED_AT)).getId();
    }

    @Test
    void 요청_이벤트는_AI_후보를_PENDING으로_한번만_저장한다() {
        consume(sessionId);
        assertThat(service.addRequester(sessionId))
            .isEqualTo(SimulationRecommendationResult.ALREADY_APPLIED);
        consume(sessionId);

        assertThat(recommendations.findAll()).singleElement().satisfies(recommendation -> {
            assertThat(recommendation.getOwnerUserId()).isEqualTo(target);
            assertThat(recommendation.getCandidateUserId()).isEqualTo(requester);
            assertThat(recommendation.getStatus()).isEqualTo(SimulationRecommendationStatus.PENDING);
            assertThat(recommendation.getRecommendationCycleId()).isNull();
        });
        assertThat(count("recommendation_batches")).isZero();
        assertThat(count("recommendation_items")).isZero();
    }

    @Test
    void READY_배치가_있으면_AI_후보를_마지막_순위에_추가한다() {
        Long existingCandidate = user("일반후보");
        RecommendationBatch ready = readyBatch();
        items.saveAndFlush(new RecommendationItem(ready.getId(), existingCandidate, 1));

        consume(sessionId);

        assertThat(items.findAllByRecommendationBatchId(ready.getId()))
            .hasSize(2)
            .anySatisfy(item -> {
                assertThat(item.getCandidateUserId()).isEqualTo(requester);
                assertThat(item.getRankingOrder()).isEqualTo(2);
            });
        assertThat(recommendations.findAll()).singleElement().satisfies(recommendation -> {
            assertThat(recommendation.getStatus()).isEqualTo(SimulationRecommendationStatus.INCLUDED);
            assertThat(recommendation.getRecommendationCycleId())
                .isEqualTo(ready.getRecommendationCycleId());
        });
    }

    @Test
    void READY_배치에_이미_있는_AI_후보는_중복_추가하지_않고_순서를_유지한다() {
        Long existingCandidate = user("일반후보");
        RecommendationBatch ready = readyBatch();
        items.save(new RecommendationItem(ready.getId(), requester, 1));
        items.saveAndFlush(new RecommendationItem(ready.getId(), existingCandidate, 2));

        consume(sessionId);

        List<RecommendationItem> stored = items.findAllByRecommendationBatchId(ready.getId());
        assertThat(stored).hasSize(2);
        assertThat(stored).filteredOn(item -> item.getCandidateUserId().equals(requester))
            .singleElement()
            .satisfies(item -> {
                assertThat(item.getRankingOrder()).isEqualTo(1);
            });
        assertThat(recommendations.findAll()).singleElement().satisfies(recommendation -> {
            assertThat(recommendation.getStatus()).isEqualTo(SimulationRecommendationStatus.INCLUDED);
            assertThat(recommendation.getRecommendationCycleId())
                .isEqualTo(ready.getRecommendationCycleId());
        });
    }

    @Test
    void 같은_이벤트를_동시에_처리해도_AI_후보는_한번만_저장한다() throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return service.addRequester(sessionId);
            });
            var second = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return service.addRequester(sessionId);
            });
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(SimulationRecommendationResult.APPLIED,
                    SimulationRecommendationResult.ALREADY_APPLIED);
        }
        assertThat(recommendations.count()).isOne();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {"pass", "block", "ownerWithdrawn", "candidateWithdrawn", "ownerInactive",
            "candidateInactive", "rejected", "pending", "matched", "missingProfile"}
    )
    void 추천_제외_조건에_해당하면_AI_후보로_저장하지_않는다(String policy) {
        switch (policy) {
            case "pass" -> jdbc.update("""
                INSERT INTO recommendation_passes (passer_user_id, passed_user_id, created_at)
                VALUES (?, ?, NOW(6))
                """, target, requester);
            case "block" -> jdbc.update("""
                INSERT INTO user_blocks (blocker_user_id, blocked_user_id, blocked_at)
                VALUES (?, ?, NOW(6))
                """, requester, target);
            case "ownerWithdrawn" -> jdbc.update("UPDATE users SET status='WITHDRAWN' WHERE id=?", target);
            case "candidateWithdrawn" -> jdbc.update("UPDATE users SET status='WITHDRAWN' WHERE id=?", requester);
            case "ownerInactive" -> jdbc.update("UPDATE users SET status='ONBOARDING' WHERE id=?", target);
            case "candidateInactive" -> jdbc.update("UPDATE users SET status='ONBOARDING' WHERE id=?", requester);
            case "rejected", "pending" -> jdbc.update("""
                INSERT INTO likes (sender_id, receiver_id, status, created_at) VALUES (?, ?, ?, NOW(6))
                """, target, requester, policy.equals("rejected") ? "REJECTED" : "PENDING");
            case "matched" -> jdbc.update("""
                INSERT INTO matches (sender_id, receiver_id, status, matched_at)
                VALUES (?, ?, 'ENDED', NOW(6))
                """, requester, target);
            case "missingProfile" -> jdbc.update("DELETE FROM profiles WHERE user_id=?", requester);
            default -> throw new IllegalArgumentException(policy);
        }

        consume(sessionId);

        assertThat(service.addRequester(sessionId)).isEqualTo(SimulationRecommendationResult.SKIPPED);
        assertThat(recommendations.count()).isZero();
    }

    @ParameterizedTest
    @EnumSource(AiSimulationSessionStatus.class)
    void 늦게_처리된_요청_이벤트도_현재_AI_시뮬레이션_상태와_관계없이_후보를_저장한다(
        AiSimulationSessionStatus status) {
        jdbc.update("UPDATE ai_simulation_sessions SET status=? WHERE id=?", status.name(), sessionId);

        consume(sessionId);

        assertThat(recommendations.count()).isOne();
        assertThat(sessions.findById(sessionId).orElseThrow().getStatus()).isEqualTo(status);
    }

    @Test
    void AI_후보를_저장하지_못하면_Consumer_처리에_실패하고_트랜잭션을_롤백한다() {
        jdbc.execute("""
            ALTER TABLE simulation_recommendations
            ADD CONSTRAINT test_reject_simulation_recommendation CHECK (status <> 'PENDING')
            """);
        try {
            assertThatThrownBy(() -> consume(sessionId))
                .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(recommendations.count()).isZero();
        } finally {
            jdbc.execute("""
                ALTER TABLE simulation_recommendations
                DROP CHECK test_reject_simulation_recommendation
                """);
        }
        consume(sessionId);
        assertThat(recommendations.count()).isOne();
    }

    @Test
    void AI_시뮬레이션_기록이_없거나_상대방이_지정되지_않으면_추천_오류를_전달한다() {
        assertThatThrownBy(() -> consume(Long.MAX_VALUE))
            .isInstanceOfSatisfying(AiSimulationBusinessException.class,
                exception -> assertThat(exception.getErrorCode())
                    .isEqualTo(AiSimulationErrorCode.SIMULATION_NOT_FOUND));
        jdbc.update("UPDATE ai_simulation_sessions SET target_user_id=NULL WHERE id=?", sessionId);

        assertThatThrownBy(() -> consume(sessionId))
            .isInstanceOfSatisfying(AiSimulationBusinessException.class,
                exception -> assertThat(exception.getErrorCode())
                    .isEqualTo(AiSimulationErrorCode.SIMULATION_TARGET_USER_MISSING));
        assertThat(recommendations.count()).isZero();
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private Long user(String name) {
        User user = User.create(name, LocalDate.of(2000, 1, 1), Gender.MALE, CREATED_AT);
        user.activate(CREATED_AT);
        return users.saveAndFlush(user).getId();
    }

    private RecommendationBatch readyBatch() {
        RecommendationCycle cycle = cycles.saveAndFlush(new RecommendationCycle(
            target, 100L, 0L, CREATED_AT));
        return batches.saveAndFlush(new RecommendationBatch(
            target, cycle.getId(), RecommendationGenerationType.DEFAULT,
            RecommendationBatchStatus.READY, CREATED_AT, null));
    }

    private void consume(Long simulationId) {
        var event = new AiSimulationEventFactory().requested(simulationId, CREATED_AT);
        consumer.consume(new ConsumerRecord<Long, AiSimulationRequestedEvent>(
            "test-requested", 2, 42L, simulationId, event));
    }
}
