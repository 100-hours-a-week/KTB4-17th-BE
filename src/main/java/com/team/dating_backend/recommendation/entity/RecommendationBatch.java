package com.team.dating_backend.recommendation.entity;

import com.team.dating_backend.recommendation.enums.RecommendationBatchStatus;
import com.team.dating_backend.recommendation.enums.RecommendationGenerationType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(
    name = "recommendation_batches",
    uniqueConstraints = @UniqueConstraint(
        name = "uk_recommendation_batches_user_status",
        columnNames = {"user_id", "status"}
    )
)
public class RecommendationBatch {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "recommendation_cycle_id", nullable = false)
    private Long recommendationCycleId;

    @Enumerated(EnumType.STRING)
    @Column(name = "generation_type", nullable = false, length = 20)
    private RecommendationGenerationType generationType;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private RecommendationBatchStatus status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "activated_at")
    private LocalDateTime activatedAt;

    public RecommendationBatch(
        Long userId,
        Long recommendationCycleId,
        RecommendationGenerationType generationType,
        RecommendationBatchStatus status,
        LocalDateTime createdAt,
        LocalDateTime activatedAt) {
        this.userId = userId;
        this.recommendationCycleId = recommendationCycleId;
        this.generationType = generationType;
        this.status = status;
        this.createdAt = createdAt;
        this.activatedAt = activatedAt;
    }

    public void activate(LocalDateTime activatedAt) {
        this.status = RecommendationBatchStatus.ACTIVE;
        this.activatedAt = activatedAt;
    }

}
