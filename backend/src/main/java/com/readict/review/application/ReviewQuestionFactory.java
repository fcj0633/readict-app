package com.readict.review.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.readict.favorites.application.FavoriteReviewMaterials.Example;
import com.readict.lexical.application.ReviewLexicon;
import com.readict.review.application.ReviewMaterialResolver.Ready;
import com.readict.review.domain.learning.LearningTask.Phase;
import com.readict.review.domain.question.A1Index;
import org.springframework.stereotype.Component;

@Component
public class ReviewQuestionFactory {
    private final ReviewOptionIndex indices;

    public ReviewQuestionFactory(ReviewOptionIndex indices) {
        this.indices = indices;
    }

    public enum QuestionType { CHOICE, CONTEXT_RECALL, FREE_RECALL, FALLBACK_RECALL }
    public record FrozenOption(UUID id, String text, String sourceLemma, List<UUID> sourceSenseIds) {
        public FrozenOption { sourceSenseIds = List.copyOf(sourceSenseIds); }
    }
    public record Frozen(int schemaVersion, String contentHash, String materialDigest, String lemma,
                         String headword, String ipa, List<UUID> answerSenseIds, List<FrozenOption> options) {
        public Frozen {
            if (schemaVersion != 1) throw new IllegalArgumentException("Unknown frozen exercise schema");
            Objects.requireNonNull(contentHash);
            Objects.requireNonNull(materialDigest);
            Objects.requireNonNull(lemma);
            Objects.requireNonNull(headword);
            answerSenseIds = List.copyOf(answerSenseIds);
            options = List.copyOf(options);
        }
    }
    record Draft(QuestionType type, String fallback, Frozen frozen, UUID correctOptionId, Example example) {}

    Draft prepare(Phase phase, Ready material) {
        return switch (phase) {
            case N1, O2 -> choice(material);
            case N2 -> material.example() == null ? recall(QuestionType.FALLBACK_RECALL, "NO_VALID_CONTEXT", material, null)
                    : recall(QuestionType.CONTEXT_RECALL, null, material, material.example());
            case N3, O1, O3 -> recall(QuestionType.FREE_RECALL, null, material, null);
        };
    }

    private Draft choice(Ready material) {
        String lemma = material.evidence().lemmaKey();
        var random = ThreadLocalRandom.current();
        var result = indices.forDataset(material.stamp().dataset())
                .generate(lemma, random, new Random(random.nextLong()));
        if (!result.generated()) {
            if (result.reason() == A1Index.Reason.NO_READABLE_MEANING) {
                throw new ReviewLexicon.Unavailable("FINAL_CHECK_FAILED");
            }
            return recall(QuestionType.FALLBACK_RECALL, result.reason().name(), material, null);
        }
        var options = new ArrayList<FrozenOption>(4);
        UUID correct = null;
        for (var option : result.options()) {
            UUID id = UUID.randomUUID();
            options.add(new FrozenOption(id, option.text(), option.lemma(),
                    option.groups().stream().map(group -> group.id()).toList()));
            if (lemma.equals(option.lemma())) correct = id;
        }
        if (correct == null) throw new ReviewLexicon.Unavailable("FINAL_CHECK_FAILED");
        return new Draft(QuestionType.CHOICE, null, frozen(material, options), correct, null);
    }

    private static Draft recall(QuestionType type, String reason, Ready material, Example example) {
        return new Draft(type, reason, frozen(material, List.of()), null, example);
    }

    private static Frozen frozen(Ready material, List<FrozenOption> options) {
        return new Frozen(1, material.stamp().dataset().contentHash(), material.digest(), material.evidence().lemmaKey(),
                material.headword(), material.ipa(), material.usable().stream().map(sense -> sense.id()).toList(), options);
    }
}
