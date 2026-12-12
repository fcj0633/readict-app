package com.readict.review.infrastructure.persistence.mapper;

import java.time.Instant;
import java.util.UUID;
import com.readict.review.infrastructure.persistence.ReviewRows;
import org.apache.ibatis.annotations.Param;

public interface ReviewMapper {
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
    ReviewRows.Group findGroup(@Param("userId") UUID userId, @Param("groupId") UUID groupId);
    ReviewRows.Member findMember(@Param("userId") UUID userId,
            @Param("groupId") UUID groupId, @Param("taskId") UUID taskId);
    ReviewRows.Exercise findExercise(@Param("userId") UUID userId, @Param("exerciseId") UUID exerciseId);

    void insertEvent(@Param("row") ReviewRows.Event row);
    ReviewRows.Event findEventByExercise(@Param("userId") UUID userId, @Param("exerciseId") UUID exerciseId);

    void insertReceipt(@Param("row") ReviewRows.Receipt row);
    ReviewRows.Receipt findReceipt(@Param("userId") UUID userId, @Param("requestId") UUID requestId);
}
