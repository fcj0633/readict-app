package com.readict.review.infrastructure.persistence;

import java.time.Instant;
import java.util.UUID;

import com.readict.review.infrastructure.persistence.mapper.ReviewMapper;
import org.springframework.stereotype.Repository;

@Repository
public class ReviewRepository {
    private final ReviewMapper mapper;

    public ReviewRepository(ReviewMapper mapper) {
        this.mapper = mapper;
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

    public ReviewRows.Group findGroup(UUID userId, UUID groupId) {
        return mapper.findGroup(userId, groupId);
    }

    public ReviewRows.Member findMember(UUID userId, UUID groupId, UUID taskId) {
        return mapper.findMember(userId, groupId, taskId);
    }

    public ReviewRows.Exercise findExercise(UUID userId, UUID exerciseId) {
        return mapper.findExercise(userId, exerciseId);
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
}
