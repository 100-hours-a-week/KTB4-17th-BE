package com.team.dating_backend.recommendation.repository;

import com.team.dating_backend.recommendation.entity.RecommendationItem;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RecommendationItemRepository extends JpaRepository<RecommendationItem, Long> {

    List<RecommendationItem> findAllByRecommendationBatchId(Long recommendationBatchId);

    @Modifying
    @Query("DELETE FROM RecommendationItem item WHERE item.recommendationBatchId = :batchId AND item.id IN :ids")
    int deleteItems(@Param("batchId") Long batchId, @Param("ids") List<Long> ids);

    @Modifying
    @Query("DELETE FROM RecommendationItem item WHERE item.recommendationBatchId = :batchId")
    int deleteAllByBatchId(@Param("batchId") Long batchId);

    @Query("""
        SELECT count(item) > 0
        FROM RecommendationItem item
        JOIN RecommendationBatch batch ON batch.id = item.recommendationBatchId
        JOIN User requester ON requester.id = batch.userId
        JOIN User candidate ON candidate.id = item.candidateUserId
        JOIN Profile profile ON profile.user = candidate AND profile.deletedAt IS NULL
        WHERE batch.userId = :requesterUserId
          AND batch.status = com.team.dating_backend.recommendation.enums.RecommendationBatchStatus.ACTIVE
          AND requester.status = com.team.dating_backend.user.enums.UserStatus.ACTIVE
          AND candidate.id = :userId
          AND
        """ + RecommendationEligibilityQuery.ELIGIBLE_CANDIDATE_PREDICATE)
    boolean existsEligibleCandidateInActiveBatch(
        @Param("requesterUserId") Long requesterUserId,
        @Param("userId") Long userId);

    @Query("""
        SELECT new com.team.dating_backend.recommendation.repository.RecommendationItemCandidateRow(
            item.id, item.rankingOrder, candidate.id, candidate.birthDate, profile.nickname, profile.job,
            profile.mbti, region.provinceName, region.regionName)
        FROM RecommendationItem item
        JOIN RecommendationBatch batch ON batch.id = item.recommendationBatchId
        JOIN User candidate ON candidate.id = item.candidateUserId
        JOIN Profile profile ON profile.user = candidate AND profile.deletedAt IS NULL
        LEFT JOIN profile.activityRegion region
        WHERE batch.id = :batchId
          AND batch.status = com.team.dating_backend.recommendation.enums.RecommendationBatchStatus.ACTIVE
          AND (:cursorRankingOrder IS NULL OR item.rankingOrder > :cursorRankingOrder)
          AND
        """ + RecommendationEligibilityQuery.ELIGIBLE_CANDIDATE_PREDICATE + """
        ORDER BY item.rankingOrder ASC
        """)
    List<RecommendationItemCandidateRow> findEligibleItems(
        @Param("batchId") Long batchId,
        @Param("requesterUserId") Long requesterUserId,
        @Param("cursorRankingOrder") Integer cursorRankingOrder,
        Pageable pageable);

    @Query("""
        SELECT count(item)
        FROM RecommendationItem item
        JOIN RecommendationBatch batch ON batch.id = item.recommendationBatchId
        JOIN User candidate ON candidate.id = item.candidateUserId
        JOIN Profile profile ON profile.user = candidate AND profile.deletedAt IS NULL
        WHERE batch.id = :batchId
          AND batch.status = com.team.dating_backend.recommendation.enums.RecommendationBatchStatus.ACTIVE
          AND item.rankingOrder > :rankingOrder
          AND
        """ + RecommendationEligibilityQuery.ELIGIBLE_CANDIDATE_PREDICATE)
    long countEligibleItemsAfterRankingOrder(
        @Param("batchId") Long batchId,
        @Param("requesterUserId") Long requesterUserId,
        @Param("rankingOrder") Integer rankingOrder);
}
