package com.team.dating_backend.recommendation.entity;

import com.team.dating_backend.recommendation.enums.RecommendationCycleStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "recommendation_cycles")
public class RecommendationCycle {

    private static final long FIRST_RANDOM_KEY = 0L;
    private static final long FIRST_USER_ID = 0L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "start_random_key", nullable = false, updatable = false)
    private Long startRandomKey;

    @Column(name = "start_user_id", nullable = false, updatable = false)
    private Long startUserId;

    @Column(name = "cursor_random_key", nullable = false)
    private Long cursorRandomKey;

    @Column(name = "cursor_user_id", nullable = false)
    private Long cursorUserId;

    @Column(name = "is_wrapped", nullable = false)
    private boolean isWrapped;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private RecommendationCycleStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    public RecommendationCycle(
        Long userId,
        Long startRandomKey,
        Long startUserId,
        LocalDateTime createdAt) {
        this.userId = userId;
        this.startRandomKey = startRandomKey;
        this.startUserId = startUserId;
        this.cursorRandomKey = startRandomKey;
        this.cursorUserId = startUserId;
        this.status = RecommendationCycleStatus.ACTIVE;
        this.createdAt = createdAt;
    }

    public void moveCursorTo(Long randomKey, Long userId) {
        this.cursorRandomKey = randomKey;
        this.cursorUserId = userId;
    }

    public void wrap() {
        this.isWrapped = true;
        moveCursorTo(FIRST_RANDOM_KEY, FIRST_USER_ID);
    }

    public void complete(LocalDateTime now) {
        this.status = RecommendationCycleStatus.COMPLETED;
        this.completedAt = now;
    }
}
