package com.team.dating_backend.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers(disabledWithoutDocker = true)
class RecommendationBatchStorageMigrationIntegrationTest {

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() throws SQLException {
        String schema = "batch_storage_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(
            MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
            var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + schema
                + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }
        String url = MYSQL.getJdbcUrl().replace("/" + MYSQL.getDatabaseName(), "/" + schema);
        dataSource = new DriverManagerDataSource(url, "root", MYSQL.getPassword());
        jdbc = new JdbcTemplate(dataSource);
    }

    @Test
    void 기존_추천_데이터를_정리하고_사이클과_상태를_저장하는_배치_구조로_전환한다() {
        migrateToVersion("39");
        jdbc.update("""
            INSERT INTO recommendation_batches
                (id, user_id, generation_type, created_at, deleted_at)
            VALUES (1, 10, 'DEFAULT', NOW(6), NULL)
            """);
        jdbc.update("""
            INSERT INTO recommendation_items
                (id, recommendation_batch_id, candidate_user_id, ranking_order, simulation_requested)
            VALUES (1, 1, 20, 1, TRUE)
            """);

        migrateToVersion("40");

        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM recommendation_items", Long.class)).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM recommendation_batches", Long.class)).isZero();
        assertThat(columns("recommendation_batches"))
            .contains("recommendation_cycle_id", "status", "activated_at");
        assertThat(columns("recommendation_batches")).doesNotContain("deleted_at");
        assertThat(jdbc.queryForObject("""
            SELECT is_nullable
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'recommendation_batches'
              AND column_name = 'recommendation_cycle_id'
            """, String.class)).isEqualTo("NO");
        assertThat(columns("recommendation_items"))
            .contains("is_simulation_requested")
            .doesNotContain("simulation_requested");

        insertUserAndCycle();
        insertBatch(2, "ACTIVE");
        insertBatch(3, "READY");
        jdbc.update("""
            INSERT INTO recommendation_items
                (recommendation_batch_id, candidate_user_id, ranking_order, is_simulation_requested)
            VALUES (2, 20, 1, TRUE)
            """);

        assertThat(jdbc.queryForObject("""
            SELECT is_simulation_requested
            FROM recommendation_items
            WHERE recommendation_batch_id = 2
            """, Boolean.class)).isTrue();
        assertThatThrownBy(() -> insertBatch(4, "ACTIVE"))
            .rootCause().isInstanceOf(SQLException.class);
    }

    private void migrateToVersion(String target) {
        var configuration = Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration");
        if (target != null) {
            configuration.target(target);
        }
        configuration.load().migrate();
    }

    private void insertBatch(long id, String status) {
        jdbc.update("""
            INSERT INTO recommendation_batches
                (id, user_id, recommendation_cycle_id, generation_type, status,
                 created_at, activated_at)
            VALUES (?, 10, 1, 'DEFAULT', ?, NOW(6), NOW(6))
            """, id, status);
    }

    private void insertUserAndCycle() {
        jdbc.update("""
            INSERT INTO users
                (id, birth_date, created_at, last_accessed_at, name, updated_at,
                 face_verification_status, gender, persona_onboarding_status, status,
                 recommendation_random_key)
            VALUES
                (10, '1996-01-01', NOW(6), NOW(6), '회원', NOW(6),
                 'NOT_VERIFIED', 'MALE', 'PENDING', 'ACTIVE', 100),
                (20, '1996-01-01', NOW(6), NOW(6), '후보', NOW(6),
                 'NOT_VERIFIED', 'FEMALE', 'PENDING', 'ACTIVE', 200)
            """);
        jdbc.update("""
            INSERT INTO recommendation_cycles
                (id, user_id, start_random_key, start_user_id, cursor_random_key,
                 cursor_user_id, is_wrapped, status, created_at)
            VALUES
                (1, 10, 100, 0, 100, 0, FALSE, 'ACTIVE', NOW(6))
            """);
    }

    private java.util.List<String> columns(String table) {
        return jdbc.queryForList("""
            SELECT column_name
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = ?
            ORDER BY ordinal_position
            """, String.class, table);
    }
}
