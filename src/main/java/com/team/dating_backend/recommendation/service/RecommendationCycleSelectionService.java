package com.team.dating_backend.recommendation.service;

import com.team.dating_backend.profile.enums.Drinking;
import com.team.dating_backend.profile.enums.Religion;
import com.team.dating_backend.profile.enums.Smoking;
import com.team.dating_backend.recommendation.entity.RecommendationCycle;
import com.team.dating_backend.recommendation.entity.RecommendationPreference;
import com.team.dating_backend.recommendation.enums.RecommendationCycleStatus;
import com.team.dating_backend.recommendation.enums.RecommendationErrorCode;
import com.team.dating_backend.recommendation.enums.RecommendationGenerationType;
import com.team.dating_backend.recommendation.exception.RecommendationBusinessException;
import com.team.dating_backend.recommendation.repository.RecommendationCandidatePosition;
import com.team.dating_backend.recommendation.repository.RecommendationCandidateRepository;
import com.team.dating_backend.recommendation.repository.RecommendationCycleRepository;
import com.team.dating_backend.recommendation.repository.RecommendationPreferenceRepository;
import com.team.dating_backend.user.entity.User;
import com.team.dating_backend.user.enums.Gender;
import com.team.dating_backend.user.enums.UserStatus;
import com.team.dating_backend.user.repository.UserRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RecommendationCycleSelectionService {

    private static final int MAX_CANDIDATES = 300;
    private static final long FIRST_USER_ID = 0L;

    private final UserRepository userRepository;
    private final RecommendationCycleRepository recommendationCycleRepository;
    private final RecommendationCandidateRepository recommendationCandidateRepository;
    private final RecommendationPreferenceRepository recommendationPreferenceRepository;

    @Transactional
    public RecommendationCycleSelection selectCandidates(Long requesterUserId, int limit) {
        if (limit <= 0 || limit > MAX_CANDIDATES) {
            throw new IllegalArgumentException();
        }

        User requester = activeRequesterForUpdate(requesterUserId);
        RecommendationCycle cycle = recommendationCycleRepository
            .findByUserIdAndStatus(requesterUserId, RecommendationCycleStatus.ACTIVE)
            .orElseGet(() -> createCycle(requesterUserId));
        CandidateCriteria criteria = candidateCriteria(requester);
        List<RecommendationCandidatePosition> candidates = cycle.isWrapped()
            ? selectFromWrappedRange(requesterUserId, cycle, criteria, limit)
            : selectFromCurrentPosition(requesterUserId, cycle, criteria, limit);

        return new RecommendationCycleSelection(
            cycle.getId(), candidates, cycle.getStatus() == RecommendationCycleStatus.COMPLETED,
            criteria.generationType());
    }

    private User activeRequesterForUpdate(Long requesterUserId) {
        User requester = userRepository.findByIdForUpdate(requesterUserId)
            .orElseThrow(() -> new RecommendationBusinessException(
                RecommendationErrorCode.REQUESTER_NOT_ACTIVE));
        if (requester.getStatus() != UserStatus.ACTIVE) {
            throw new RecommendationBusinessException(RecommendationErrorCode.REQUESTER_NOT_ACTIVE);
        }
        return requester;
    }

    private RecommendationCycle createCycle(Long requesterUserId) {
        long startRandomKey = ThreadLocalRandom.current().nextLong(Long.MAX_VALUE);
        return recommendationCycleRepository.save(new RecommendationCycle(
            requesterUserId, startRandomKey, FIRST_USER_ID, LocalDateTime.now()));
    }

    private List<RecommendationCandidatePosition> selectFromCurrentPosition(
        Long requesterUserId,
        RecommendationCycle cycle,
        CandidateCriteria criteria,
        int limit) {
        List<RecommendationCandidatePosition> selected = new ArrayList<>(findAfterCursor(
            requesterUserId, cycle, criteria, limit));
        if (selected.size() == limit) {
            moveCursorToLast(cycle, selected);
            return selected;
        }

        cycle.wrap();
        int remaining = limit - selected.size();
        List<RecommendationCandidatePosition> wrapped = findInWrappedRange(
            requesterUserId, cycle, criteria, remaining);
        selected.addAll(wrapped);
        finishWrappedSelection(requesterUserId, cycle, criteria, wrapped, remaining);
        return selected;
    }

    private List<RecommendationCandidatePosition> selectFromWrappedRange(
        Long requesterUserId,
        RecommendationCycle cycle,
        CandidateCriteria criteria,
        int limit) {
        List<RecommendationCandidatePosition> selected = findInWrappedRange(
            requesterUserId, cycle, criteria, limit);
        finishWrappedSelection(requesterUserId, cycle, criteria, selected, limit);
        return selected;
    }

    private void finishWrappedSelection(
        Long requesterUserId,
        RecommendationCycle cycle,
        CandidateCriteria criteria,
        List<RecommendationCandidatePosition> selected,
        int requestedCount) {
        moveCursorToLast(cycle, selected);
        boolean reachedStart = selected.size() < requestedCount
            || findInWrappedRange(requesterUserId, cycle, criteria, 1).isEmpty();
        if (reachedStart) {
            cycle.complete(LocalDateTime.now());
        }
    }

    private List<RecommendationCandidatePosition> findAfterCursor(
        Long requesterUserId,
        RecommendationCycle cycle,
        CandidateCriteria criteria,
        int limit) {
        return recommendationCandidateRepository.findEligibleCandidatePositionsAfterCursor(
            requesterUserId, criteria.candidateGenders(),
            criteria.birthDateAfter(), criteria.birthDateOnOrBefore(),
            criteria.minHeight(), criteria.maxHeight(),
            criteria.religionUnrestricted(), criteria.religion(),
            criteria.drinkingUnrestricted(), criteria.drinking(),
            criteria.smokingUnrestricted(), criteria.smoking(),
            cycle.getCursorRandomKey(), cycle.getCursorUserId(), cycle.getId(), limit);
    }

    private List<RecommendationCandidatePosition> findInWrappedRange(
        Long requesterUserId,
        RecommendationCycle cycle,
        CandidateCriteria criteria,
        int limit) {
        return recommendationCandidateRepository.findEligibleCandidatePositionsInWrappedRange(
            requesterUserId, criteria.candidateGenders(),
            criteria.birthDateAfter(), criteria.birthDateOnOrBefore(),
            criteria.minHeight(), criteria.maxHeight(),
            criteria.religionUnrestricted(), criteria.religion(),
            criteria.drinkingUnrestricted(), criteria.drinking(),
            criteria.smokingUnrestricted(), criteria.smoking(),
            cycle.getCursorRandomKey(), cycle.getCursorUserId(),
            cycle.getStartRandomKey(), cycle.getStartUserId(), cycle.getId(), limit);
    }

    private CandidateCriteria candidateCriteria(User requester) {
        RecommendationPreference preference = recommendationPreferenceRepository
            .findById(requester.getId()).orElse(null);
        Short minAge = preference == null ? null : preference.getMinAge();
        Short maxAge = preference == null ? null : preference.getMaxAge();
        List<Religion> religion = preference == null ? List.of() : preference.getReligion();
        List<Drinking> drinking = preference == null ? List.of() : preference.getDrinking();
        List<Smoking> smoking = preference == null ? List.of() : preference.getSmoking();
        List<Gender> candidateGenders = preference == null
            ? RecommendationPreference.defaultTargetGenders(requester.getGender())
            : preference.getPreferredGenders();
        boolean hasPreferenceFilters = preference != null
            && (preference.getMinAge() != null || preference.getMaxAge() != null
                || preference.getMinHeight() != null || preference.getMaxHeight() != null
                || !religion.isEmpty() || !drinking.isEmpty() || !smoking.isEmpty()
                || !candidateGenders.equals(
                    RecommendationPreference.defaultTargetGenders(requester.getGender())));
        LocalDate today = LocalDate.now();

        return new CandidateCriteria(
            candidateGenders,
            maxAge == null ? null : today.minusYears(maxAge + 1L),
            minAge == null ? null : today.minusYears(minAge),
            preference == null ? null : preference.getMinHeight(),
            preference == null ? null : preference.getMaxHeight(),
            religion.isEmpty(), valuesOrAll(religion, Religion.values()),
            drinking.isEmpty(), valuesOrAll(drinking, Drinking.values()),
            smoking.isEmpty(), valuesOrAll(smoking, Smoking.values()),
            hasPreferenceFilters
                ? RecommendationGenerationType.PREFERENCE
                : RecommendationGenerationType.DEFAULT);
    }

    private static <T> List<T> valuesOrAll(List<T> selected, T[] all) {
        return selected.isEmpty() ? List.of(all) : selected;
    }

    private static void moveCursorToLast(
        RecommendationCycle cycle,
        List<RecommendationCandidatePosition> selected) {
        if (!selected.isEmpty()) {
            RecommendationCandidatePosition last = selected.getLast();
            cycle.moveCursorTo(last.randomKey(), last.userId());
        }
    }

    private record CandidateCriteria(
        List<Gender> candidateGenders,
        LocalDate birthDateAfter,
        LocalDate birthDateOnOrBefore,
        Short minHeight,
        Short maxHeight,
        boolean religionUnrestricted,
        List<Religion> religion,
        boolean drinkingUnrestricted,
        List<Drinking> drinking,
        boolean smokingUnrestricted,
        List<Smoking> smoking,
        RecommendationGenerationType generationType) {}
}
