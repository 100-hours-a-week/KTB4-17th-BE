package com.team.dating_backend.recommendation.repository;

import com.team.dating_backend.recommendation.entity.RecommendationItem;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class RecommendationItemBulkRepository {

    private static final String INSERT_SQL = """
        INSERT INTO recommendation_items (
            recommendation_batch_id,
            candidate_user_id,
            ranking_order
        ) VALUES (?, ?, ?)
        """;

    private final JdbcTemplate jdbcTemplate;

    public void saveAll(List<RecommendationItem> items) {
        if (items.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate(INSERT_SQL, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement statement, int index) throws SQLException {
                RecommendationItem item = items.get(index);
                statement.setLong(1, item.getRecommendationBatchId());
                statement.setLong(2, item.getCandidateUserId());
                statement.setInt(3, item.getRankingOrder());
            }

            @Override
            public int getBatchSize() {
                return items.size();
            }
        });
    }
}
