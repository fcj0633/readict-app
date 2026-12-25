package com.readict.review.infrastructure.persistence;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.readict.review.domain.learning.LearningTask;
import com.readict.shared.web.ApiProblem;
import com.readict.review.infrastructure.persistence.mapper.ReviewMapper;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Repository;

@Repository
@DependsOn("flywayInitializer")
public class ReviewRepository {
    private final ReviewMapper mapper;
    private final boolean supportsSources;

    public ReviewRepository(ReviewMapper mapper) {
        this.mapper = mapper;
        this.supportsSources = mapper.supportsInitialSources();
    }

    public ReviewRows.UserState findUserState(UUID userId) {
        return mapper.findUserState(userId);
    }

    /** The caller holds the account lock and keeps its transaction open for the coordinated write. */
    public ReviewRows.UserState initializeAndLockUserState(UUID userId, Instant now) {
        mapper.initializeUserState(userId, now);
        return mapper.lockUserState(userId);
    }

    public boolean advanceUserVersion(UUID userId, long expected, long next, Instant now) {
        return mapper.advanceUserVersion(userId, expected, next, now) == 1;
    }

    public void insertProfile(ReviewRows.Profile profile) {
        mapper.insertProfile(profile);
    }

    public ReviewRows.Profile findProfile(UUID userId, UUID favoriteId) {
        return mapper.findProfile(userId, favoriteId);
    }

    public void insertTask(ReviewRows.Task task) {
        mapper.insertTask(task);
    }

    public ReviewRows.Task findTaskByObligation(UUID userId, UUID favoriteId, long planGeneration) {
        return mapper.findTaskByObligation(userId, favoriteId, planGeneration);
    }

    public ReviewRows.Task findOpenTask(UUID userId, UUID favoriteId) {
        return mapper.findOpenTask(userId, favoriteId);
    }

    public ReviewRows.Plan findPlan(UUID userId, UUID favoriteId) {
        return mapper.findPlan(userId, favoriteId);
    }

    public void insertPlan(ReviewRows.Plan plan) {
        requireUpdated(mapper.insertPlan(plan));
    }

    /** Compare both versions. A completion advances generation, a repair preserves it. */
    public void updatePlan(ReviewRows.Plan plan, long expectedGeneration, long expectedRevision) {
        if (plan.generation() < expectedGeneration || plan.generation() - expectedGeneration > 1
                || plan.revision() <= expectedRevision) throw new IllegalArgumentException("Invalid plan replacement");
        requireUpdated(mapper.updatePlan(plan, expectedGeneration, expectedRevision));
    }

    public ReviewRows.Event findEvent(UUID userId, UUID eventId) {
        return mapper.findEvent(userId, eventId);
    }

    public ReviewRows.Event findGeneratedPlanEvent(UUID userId, UUID favoriteId, long generation) {
        return mapper.findGeneratedPlanEvent(userId, favoriteId, generation);
    }

    public ReviewRows.Event findLatestPlanEvent(UUID userId, UUID favoriteId) {
        return mapper.findLatestPlanEvent(userId, favoriteId);
    }

    public ReviewRows.Group findGroup(UUID userId, UUID groupId) {
        return mapper.findGroup(userId, groupId);
    }

    public ReviewRows.Member findMember(UUID userId, UUID groupId, UUID taskId) {
        return mapper.findMember(userId, groupId, taskId);
    }

    public ReviewRows.Exercise findExercise(UUID userId, UUID exerciseId) {
        return mapper.findExercise(userId, exerciseId);
    }

    public void insertExercise(ReviewRows.Exercise exercise) {
        mapper.insertExercise(exercise);
    }

    public void insertEvent(ReviewRows.Event event) {
        mapper.insertEvent(event);
    }

    public ReviewRows.Event findEventByExercise(UUID userId, UUID exerciseId) {
        return mapper.findEventByExercise(userId, exerciseId);
    }

    public void insertReceipt(ReviewRows.Receipt receipt) {
        mapper.insertReceipt(receipt);
    }

    public ReviewRows.Receipt findReceipt(UUID userId, UUID requestId) {
        return mapper.findReceipt(userId, requestId);
    }

    public ReviewRows.Group findActiveGroup(UUID userId, LearningTask.Kind kind) {
        return mapper.findActiveGroup(userId, kind.name());
    }

    public ReviewRows.Task findTask(UUID userId, UUID taskId) {
        return mapper.findTask(userId, taskId);
    }

    public List<ReviewRows.Member> findMembers(UUID userId, UUID groupId) {
        return mapper.findMembers(userId, groupId);
    }

    public List<ReviewRows.Group> findAffectedGroups(UUID userId, UUID favoriteId) {
        return mapper.findAffectedGroups(userId, favoriteId);
    }

    public List<ReviewRows.Source> sources(UUID userId) {
        return supportsSources ? mapper.sources(userId) : List.of();
    }

    public String groupSources(UUID userId, UUID groupId) {
        String keys = supportsSources ? mapper.groupSources(userId, groupId) : null;
        return keys == null ? "" : keys;
    }

    public void saveGroupSources(UUID userId, UUID groupId, String keys) {
        if (mapper.saveGroupSources(userId, groupId, keys) != 1) throw new IllegalStateException("Missing new group");
    }

    public List<ReviewRows.Candidate> scanCandidates(List<String> keys, UUID userId, LearningTask.Kind kind, Instant cutoff,
                                                    ReviewRows.Candidate after, int limit) {
        return mapper.scanCandidates(keys, userId, kind == LearningTask.Kind.INITIAL, cutoff, after, limit);
    }

    public boolean hasUnsortableDue(UUID userId) {
        return mapper.hasUnsortableDue(userId);
    }

    public ReviewRows.Candidate findFavoriteCandidate(UUID userId, UUID favoriteId) {
        return mapper.findFavoriteCandidate(userId, favoriteId);
    }

    public void insertGroup(ReviewRows.Group group) {
        mapper.insertGroup(group);
    }

    public void insertMember(ReviewRows.Member member) {
        mapper.insertMember(member);
    }

    public void updateGroup(ReviewRows.Group group, long expectedRevision) {
        requireUpdated(mapper.updateGroup(group, expectedRevision));
    }

    public void updateMember(ReviewRows.Member member) {
        requireUpdated(mapper.updateMember(member));
    }

    public void updateQualification(ReviewRows.Task task, long expectedRevision) {
        requireUpdated(mapper.updateQualification(task, expectedRevision));
    }

    public void cancelOpenTask(UUID userId, UUID favoriteId, Instant now) {
        mapper.cancelOpenTask(userId, favoriteId, now);
    }

    public void revokeProfile(UUID userId, UUID favoriteId, Instant now) {
        requireUpdated(mapper.revokeProfile(userId, favoriteId, now));
    }

    public void deletePlan(UUID userId, UUID favoriteId) {
        mapper.deletePlan(userId, favoriteId);
    }

    public boolean hasLiveExerciseInGroup(UUID userId, UUID groupId) {
        return mapper.hasLiveExerciseInGroup(userId, groupId);
    }

    public boolean hasLiveExercise(UUID userId, UUID favoriteId) {
        return mapper.hasLiveExercise(userId, favoriteId);
    }

    public void invalidateExercise(UUID userId, UUID exerciseId, Instant now) {
        requireUpdated(mapper.invalidateExercise(userId, exerciseId, now));
    }


    public void saveAutoAudio(ReviewRows.UserState old, boolean audio, Instant at) {
        requireUpdated(mapper.saveAutoAudio(old.userId(), old.version(), audio, at));
    }

    public void saveExerciseAnswer(ReviewRows.Exercise old, String status, long attempt, long answer,
                                   UUID selected, LearningTask.Result result, Instant at) {
        requireUpdated(mapper.saveExerciseAnswer(old, status, attempt, answer, selected,
                result == null ? null : result.name(), at));
    }

    public void saveTaskTransition(ReviewRows.Task old, LearningTask next, Instant at) {
        var first = next.firstObservation();
        requireUpdated(mapper.saveTaskTransition(old, next.phase().name(), next.status().name(),
                first == null ? null : first.rating() == LearningTask.Rating.AGAIN ? 1 : 3,
                first == null ? null : first.observedAt(), first == null ? null : first.eventId(),
                next.completedAt(), next.completionEventId(), at));
    }

    public void completeProfile(ReviewRows.Profile profile, UUID eventId, Instant at) {
        requireUpdated(mapper.completeProfile(profile.userId(), profile.favoriteId(), profile.revision(), eventId, at));
    }

    public Instant latestPracticeTime(UUID userId, UUID taskId, UUID groupId) {
        return mapper.latestPracticeTime(userId, taskId, groupId);
    }

    public List<ReviewRows.Candidate> listFavorites(UUID userId, UUID after, int limit) {
        return mapper.listFavorites(userId, after, limit);
    }

    public long completionsDuring(UUID userId, LocalDate day, Instant start, Instant end, LearningTask.Kind kind) {
        return mapper.completionsDuring(userId, day, start, end, kind.name());
    }

    private static void requireUpdated(int changed) {
        if (changed != 1) {
            throw new ApiProblem(409, "REVIEW_STATE_STALE", "复习状态已变化，请刷新后重试");
        }
    }
}
