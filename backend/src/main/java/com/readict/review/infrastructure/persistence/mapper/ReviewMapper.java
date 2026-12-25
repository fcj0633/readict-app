package com.readict.review.infrastructure.persistence.mapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.review.infrastructure.persistence.ReviewRows.Candidate;
import org.apache.ibatis.annotations.Param;

public interface ReviewMapper {
    int saveAutoAudio(@Param("userId") UUID userId, @Param("revision") long revision, @Param("audio") boolean audio, @Param("at") Instant at);
    int saveExerciseAnswer(@Param("old") ReviewRows.Exercise old, @Param("status") String status,
                           @Param("attempt") long attempt, @Param("answer") long answer,
                           @Param("selected") UUID selected, @Param("result") String result, @Param("at") Instant at);
    int saveTaskTransition(@Param("old") ReviewRows.Task old, @Param("phase") String phase,
                           @Param("status") String status, @Param("rating") Integer rating,
                           @Param("observedAt") Instant observedAt, @Param("firstEvent") UUID firstEvent,
                           @Param("completedAt") Instant completedAt, @Param("completedEvent") UUID completedEvent, @Param("at") Instant at);
    int completeProfile(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId, @Param("revision") long revision, @Param("eventId") UUID eventId, @Param("at") Instant at);
    Instant latestPracticeTime(@Param("userId") UUID userId, @Param("taskId") UUID taskId, @Param("groupId") UUID groupId);
    List<Candidate> listFavorites(@Param("userId") UUID userId, @Param("after") UUID after, @Param("limit") int limit);
    long completionsDuring(@Param("userId") UUID userId, @Param("day") LocalDate day,
                           @Param("start") Instant start, @Param("end") Instant end, @Param("kind") String kind);

    void initializeUserState(@Param("userId") UUID userId, @Param("now") Instant now);
    ReviewRows.UserState findUserState(@Param("userId") UUID userId);
    ReviewRows.UserState lockUserState(@Param("userId") UUID userId);
    int advanceUserVersion(@Param("userId") UUID userId, @Param("expected") long expected,
                           @Param("next") long next, @Param("now") Instant now);

    void insertProfile(@Param("row") ReviewRows.Profile row);
    ReviewRows.Profile findProfile(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId);

    void insertTask(@Param("row") ReviewRows.Task row);
    ReviewRows.Task findTaskByObligation(@Param("userId") UUID userId,
            @Param("favoriteId") UUID favoriteId, @Param("planGeneration") long planGeneration);
    ReviewRows.Task findOpenTask(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId);

    ReviewRows.Plan findPlan(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId);
    int insertPlan(@Param("row") ReviewRows.Plan row);
    int updatePlan(@Param("row") ReviewRows.Plan row, @Param("expectedGeneration") long expectedGeneration,
                   @Param("expectedRevision") long expectedRevision);
    ReviewRows.Event findEvent(@Param("userId") UUID userId, @Param("eventId") UUID eventId);
    ReviewRows.Event findGeneratedPlanEvent(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId,
                                           @Param("generation") long generation);
    ReviewRows.Event findLatestPlanEvent(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId);
    ReviewRows.Group findGroup(@Param("userId") UUID userId, @Param("groupId") UUID groupId);
    ReviewRows.Member findMember(@Param("userId") UUID userId,
            @Param("groupId") UUID groupId, @Param("taskId") UUID taskId);
    ReviewRows.Exercise findExercise(@Param("userId") UUID userId, @Param("exerciseId") UUID exerciseId);

    void insertExercise(@Param("row") ReviewRows.Exercise row);
    void insertEvent(@Param("row") ReviewRows.Event row);
    ReviewRows.Event findEventByExercise(@Param("userId") UUID userId, @Param("exerciseId") UUID exerciseId);

    void insertReceipt(@Param("row") ReviewRows.Receipt row);
    ReviewRows.Receipt findReceipt(@Param("userId") UUID userId, @Param("requestId") UUID requestId);

    ReviewRows.Group findActiveGroup(@Param("userId") UUID userId, @Param("kind") String kind);
    ReviewRows.Task findTask(@Param("userId") UUID userId, @Param("taskId") UUID taskId);
    List<ReviewRows.Member> findMembers(@Param("userId") UUID userId, @Param("groupId") UUID groupId);
    List<ReviewRows.Group> findAffectedGroups(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId);
    boolean supportsInitialSources();
    List<ReviewRows.Source> sources(@Param("userId") UUID userId);
    String groupSources(@Param("userId") UUID userId, @Param("groupId") UUID groupId);
    int saveGroupSources(@Param("userId") UUID userId, @Param("groupId") UUID groupId, @Param("keys") String keys);
    List<Candidate> scanCandidates(@Param("keys") List<String> keys, @Param("userId") UUID userId, @Param("initial") boolean initial,
            @Param("cutoff") Instant cutoff, @Param("after") Candidate after, @Param("limit") int limit);
    boolean hasUnsortableDue(@Param("userId") UUID userId);
    Candidate findFavoriteCandidate(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId);
    void insertGroup(@Param("row") ReviewRows.Group row);
    void insertMember(@Param("row") ReviewRows.Member row);
    int updateGroup(@Param("row") ReviewRows.Group row, @Param("expectedRevision") long expectedRevision);
    int updateMember(@Param("row") ReviewRows.Member row);
    int updateQualification(@Param("row") ReviewRows.Task row, @Param("expectedRevision") long expectedRevision);
    int cancelOpenTask(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId, @Param("now") Instant now);
    int revokeProfile(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId, @Param("now") Instant now);
    int deletePlan(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId);
    boolean hasLiveExerciseInGroup(@Param("userId") UUID userId, @Param("groupId") UUID groupId);
    boolean hasLiveExercise(@Param("userId") UUID userId, @Param("favoriteId") UUID favoriteId);
    int invalidateExercise(@Param("userId") UUID userId, @Param("exerciseId") UUID exerciseId, @Param("now") Instant now);
}
