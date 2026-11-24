package com.team.dating_backend.recommendation.entity;

import com.team.dating_backend.recommendation.enums.SimulationRecommendationStatus;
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
    name = "simulation_recommendations",
    uniqueConstraints = @UniqueConstraint(
        name = "uk_simulation_recommendations_owner_candidate",
        columnNames = {"owner_user_id", "candidate_user_id"}
    )
)
public class SimulationRecommendation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_user_id", nullable = false, updatable = false)
    private Long ownerUserId;

    @Column(name = "candidate_user_id", nullable = false, updatable = false)
    private Long candidateUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private SimulationRecommendationStatus status;

    @Column(name = "recommendation_cycle_id")
    private Long recommendationCycleId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    public SimulationRecommendation(Long ownerUserId, Long candidateUserId, LocalDateTime createdAt) {
        this.ownerUserId = ownerUserId;
        this.candidateUserId = candidateUserId;
        this.status = SimulationRecommendationStatus.PENDING;
        this.createdAt = createdAt;
    }

    public void includeIn(Long recommendationCycleId) {
        this.status = SimulationRecommendationStatus.INCLUDED;
        this.recommendationCycleId = recommendationCycleId;
    }
}
