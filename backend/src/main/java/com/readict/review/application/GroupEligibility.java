package com.readict.review.application;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.readict.review.domain.learning.LearningEligibility;
import com.readict.review.domain.learning.LearningTask;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTask.Observation;
import com.readict.review.domain.learning.LearningTask.Qualification;
import com.readict.review.domain.learning.LearningTask.Rating;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class GroupEligibility {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final ReviewRepository reviews;

    public GroupEligibility(ReviewRepository reviews) {
        this.reviews = reviews;
    }

    public record Input(ReviewRows.Candidate candidate, ReviewRows.Profile profile, ReviewRows.Task task,
                        ReviewRows.Plan plan, LearningTask.Obligation obligation, long activeVersion) {}

    /**
     * Use bounded material/state checks at the supplied generation. Use a null verifiedObligation for uncertainty.
     * For a new DUE obligation, only return its identity after verifying the plan/generation and completion basis.
     * An existing OPEN obligation may carry a confirmed blocker even when its current plan cannot be trusted.
     */
    @FunctionalInterface
    public interface Probe {
        Proof verify(Input input);
    }

    /** Only a stable reason code and optional digest may be retained. UNCHECKED signifies an inconclusive check. */
    public record Proof(LearningTask.Obligation verifiedObligation, Qualification qualification,
                        long activeVersion, String ruleVersion, String digest) {
        public Proof {
            Objects.requireNonNull(qualification);
            if (activeVersion < 0 || ruleVersion == null || !ruleVersion.matches("[A-Za-z0-9_.:-]{1,64}")
                    || digest != null && !digest.matches("[0-9a-f]{64}")
                    || qualification.reasons().stream().anyMatch(code -> !code.matches("[A-Z][A-Z0-9_]{0,63}"))) {
                throw new IllegalArgumentException("Invalid safe qualification evidence");
            }
        }

        boolean actionable(Input input) {
            return activeVersion == input.activeVersion() && input.obligation().equals(verifiedObligation)
                    && qualification.eligibility() != Eligibility.UNCHECKED;
        }
    }

    Input inspect(UUID userId, ReviewRows.Candidate candidate, Instant cutoff, long activeVersion) {
        UUID favorite = candidate.favoriteId();
        var profile = reviews.findProfile(userId, favorite);
        if (!validProfile(profile, candidate.createdAt())) return null;
        var task = reviews.findOpenTask(userId, favorite);
        var plan = reviews.findPlan(userId, favorite);
        var due = plan == null ? null : new LearningEligibility.DueEvidence(plan.generation(), plan.actualDueAt());
        var life = new LearningEligibility.Profile(userId, favorite,
                LearningEligibility.Lifecycle.valueOf(profile.lifecycle()), profile.firstCompletedAt(),
                profile.firstCompletionEventId(), profile.revokedAt());
        var assessment = LearningEligibility.assess(life, task == null ? null : toLearningTask(task), due, cutoff);
        if (assessment.availability() != LearningEligibility.Availability.PENDING) return null;
        var obligation = assessment.obligation();
        if (task == null && reviews.findTaskByObligation(userId, favorite, obligation.generation()) != null) {
            return null;
        }
        return new Input(candidate, profile, task, plan, obligation, activeVersion);
    }

    static boolean validProfile(ReviewRows.Profile row, Instant createdAt) {
        return row != null && row.revokedAt() == null && row.favoriteCreatedAt().equals(createdAt)
                && new LearningEligibility.Profile(row.userId(), row.favoriteId(),
                LearningEligibility.Lifecycle.valueOf(row.lifecycle()), row.firstCompletedAt(),
                row.firstCompletionEventId(), null).reliable()
                && (row.firstCompletedAt() == null || !row.firstCompletedAt().isBefore(createdAt));
    }

    /** The phase and first observation are carried forward verbatim when an existing obligation is qualified. */
    ReviewRows.Task store(Input input, Proof proof, Instant now) {
        if (!proof.actionable(input)) throw new IllegalArgumentException("Outdated qualification");
        var current = input.task();
        var qualified = current == null
                ? LearningTask.open(UUID.randomUUID(), input.obligation(), proof.qualification())
                : toLearningTask(current).withQualification(proof.qualification());
        long revision = current == null ? 1 : Math.incrementExact(current.revision());
        var basis = JSON.createObjectNode().put("activeVersion", proof.activeVersion())
                .put("profileRevision", input.profile().revision()).put("ruleVersion", proof.ruleVersion())
                .put("phase", qualified.phase().name());
        basis.put("planRevision", input.plan() == null ? 0 : input.plan().revision());
        if (proof.digest() != null) basis.put("sourceDigest", proof.digest());
        String basisJson = JSON.writeValueAsString(basis);
        var reasons = JSON.valueToTree(proof.qualification().reasons().stream().sorted().toList());
        if (current != null && current.eligibility().equals(proof.qualification().eligibility().name())
                && current.eligibilityBasis() != null && JSON.readTree(basisJson).equals(JSON.readTree(current.eligibilityBasis()))
                && reasons.equals(JSON.readTree(current.blockReasons()))) return current;
        var first = qualified.firstObservation();
        var obligation = qualified.obligation();
        var row = new ReviewRows.Task(qualified.id(), obligation.userId(), obligation.favoriteId(),
                obligation.kind().name(), obligation.generation(), obligation.originalDueAt(), qualified.phase().name(),
                qualified.status().name(), first == null ? null : first.rating() == Rating.AGAIN ? 1 : 3,
                first == null ? null : first.observedAt(), first == null ? null : first.eventId(),
                proof.qualification().eligibility().name(),
                JSON.writeValueAsString(reasons),
                basisJson, now, null, null, null, revision,
                current == null ? now : current.createdAt(), now);
        if (current == null) {
            reviews.insertTask(row);
        } else {
            reviews.updateQualification(row, current.revision());
        }
        return row;
    }

    Eligibility currentStatus(ReviewRows.Task task, long activeVersion) {
        if (task.eligibilityBasis() == null || task.checkedAt() == null) return Eligibility.UNCHECKED;
        var favorite = reviews.findFavoriteCandidate(task.userId(), task.favoriteId());
        var profile = reviews.findProfile(task.userId(), task.favoriteId());
        if (favorite == null || !validProfile(profile, favorite.createdAt())) return Eligibility.UNCHECKED;
        var plan = reviews.findPlan(task.userId(), task.favoriteId());
        boolean initial = "INITIAL".equals(task.kind());
        if (initial != "NEW".equals(profile.lifecycle()) || initial && plan != null) return Eligibility.UNCHECKED;
        try {
            var basis = JSON.readTree(task.eligibilityBasis());
            return basis.path("activeVersion").asLong(-1) == activeVersion
                    && basis.path("profileRevision").asLong(-1) == profile.revision()
                    && basis.path("planRevision").asLong(-1) == (plan == null ? 0 : plan.revision())
                    && basis.path("phase").asText().equals(task.phase()) && basis.path("ruleVersion").isString()
                    ? Eligibility.valueOf(task.eligibility()) : Eligibility.UNCHECKED;
        } catch (tools.jackson.core.JacksonException failure) {
            return Eligibility.UNCHECKED;
        }
    }

    private static LearningTask toLearningTask(ReviewRows.Task task) {
        var obligation = new LearningTask.Obligation(task.userId(), task.favoriteId(),
                LearningTask.Kind.valueOf(task.kind()), task.planGeneration(), task.originalDueAt());
        var eligibility = Eligibility.valueOf(task.eligibility());
        var reasons = new java.util.HashSet<String>();
        for (var item : JSON.readTree(task.blockReasons())) reasons.add(item.asText());
        var first = task.firstRating() == null ? null : new Observation(
                task.firstRating() == 1 ? Rating.AGAIN : Rating.GOOD, task.firstObservedAt(), task.firstEventId());
        return new LearningTask(task.id(), obligation, LearningTask.Phase.valueOf(task.phase()),
                LearningTask.Status.valueOf(task.status()), new Qualification(eligibility, reasons),
                first, task.completedEventId(), task.completedAt(), task.canceledAt());
    }
}
