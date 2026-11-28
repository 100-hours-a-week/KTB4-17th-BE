package com.team.dating_backend.recommendation.repository;

import com.team.dating_backend.user.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RecommendationCandidateRepository
    extends
        JpaRepository<User, Long>,
        RecommendationCandidateRandomRepository {

    @Query("""
        SELECT count(candidate) > 0 FROM User candidate
        JOIN Profile profile ON profile.user = candidate AND profile.deletedAt IS NULL
        WHERE candidate.id = :candidateUserId AND
        """ + RecommendationEligibilityQuery.ELIGIBLE_CANDIDATE_PREDICATE)
    boolean isEligibleWithoutPreferences(@Param("requesterUserId") Long requesterUserId,
        @Param("candidateUserId") Long candidateUserId);

}
