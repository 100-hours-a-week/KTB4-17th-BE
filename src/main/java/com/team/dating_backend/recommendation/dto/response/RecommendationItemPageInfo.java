package com.team.dating_backend.recommendation.dto.response;

public record RecommendationItemPageInfo(
    Long nextCursor,
    boolean hasNext,
    Long batchId,
    int remainingCount) {}
