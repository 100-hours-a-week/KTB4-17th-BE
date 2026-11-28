package com.team.dating_backend.recommendation.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.team.dating_backend.recommendation.entity.RecommendationCycle;
import com.team.dating_backend.recommendation.enums.RecommendationCycleStatus;
import com.team.dating_backend.user.entity.User;
import com.team.dating_backend.user.enums.Gender;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@DataJpaTest(
    properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
    }
)
@Testcontainers(disabledWithoutDocker = true)
class RecommendationCycleRepositoryIntegrationTest {

    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 11, 21, 10, 0);

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    private RecommendationCycleRepository repository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void ACTIVE_추천_사이클을_저장하고_사용자별로_조회한다() {
        User user = User.create(
            "회원", LocalDate.of(1996, 1, 1), Gender.FEMALE, CREATED_AT);
        user.activate(CREATED_AT);
        entityManager.persist(user);
        RecommendationCycle cycle = repository.save(
            new RecommendationCycle(user.getId(), 300L, 7L, CREATED_AT));
        entityManager.flush();
        entityManager.clear();

        assertThat(repository.findByUserIdAndStatus(
            user.getId(), RecommendationCycleStatus.ACTIVE))
            .hasValueSatisfying(saved -> {
                assertThat(saved.getId()).isEqualTo(cycle.getId());
                assertThat(saved.getStartRandomKey()).isEqualTo(300L);
                assertThat(saved.getStartUserId()).isEqualTo(7L);
                assertThat(saved.getCursorRandomKey()).isEqualTo(300L);
                assertThat(saved.getCursorUserId()).isEqualTo(7L);
                assertThat(saved.isWrapped()).isFalse();
                assertThat(saved.getCompletedAt()).isNull();
            });
        assertThat(jdbcTemplate.queryForObject("""
            SELECT data_type
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'recommendation_cycles'
              AND column_name = 'status'
            """, String.class)).isEqualTo("varchar");
    }
}
