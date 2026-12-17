package com.readict.review.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import com.readict.favorites.application.FavoriteReviewMaterials;
import com.readict.favorites.application.FavoriteReviewMaterials.Evidence;
import com.readict.favorites.application.FavoriteReviewMaterials.Example;
import com.readict.lexical.application.ReviewLexicon;
import com.readict.lexical.application.ReviewLexicon.Sense;
import com.readict.lexical.application.ReviewLexicon.Stamp;
import com.readict.lexical.core.DictionaryJson.DictionaryFailure;
import com.readict.lexical.core.DictionaryJson;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Qualification;
import com.readict.review.domain.question.A1Rules;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class ReviewMaterialResolver {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> METHODS = Set.of("SOURCE_HEADWORD", "EXACT", "INFLECTION");
    private final ReviewLexicon lexicon;
    private final FavoriteReviewMaterials favorites;

    private final LongTermPlans plans;

    public ReviewMaterialResolver(ReviewLexicon lexicon, FavoriteReviewMaterials favorites, LongTermPlans plans) {
        this.lexicon = lexicon;
        this.favorites = favorites;
        this.plans = plans;
    }

    public sealed interface Material permits Ready, Blocked, Retry {}
    public record Ready(Stamp stamp, Evidence evidence, String headword, String ipa, List<Sense> legal,
                        List<Sense> usable, String digest, Example example) implements Material {
        public Ready {
            legal = List.copyOf(legal);
            usable = List.copyOf(usable);
        }
    }
    public record Blocked(Stamp stamp, Evidence evidence, String reason) implements Material {}
    public record Retry(String reason) implements Material {}

    public Material resolve(UUID user, UUID favorite, long expectedVersion, boolean withContext) {
        return resolve(user, favorite, expectedVersion, withContext, "");
    }

    Material resolve(UUID user, UUID favorite, long expectedVersion, boolean withContext, String sourceKeys) {
        try {
            var stamp = lexicon.active();
            if (stamp.activeVersion() != expectedVersion) return new Retry("DICTIONARY_STALE");
            var evidence = favorites.evidence(user, favorite);
            if (evidence == null) return new Retry("FAVORITE_STATE_CHANGED");
            return resolve(user, favorite, stamp, evidence, withContext, sourceKeys);
        } catch (ReviewLexicon.Unavailable | DictionaryFailure | DataAccessException trouble) {
            return new Retry("DICTIONARY_RETRY_REQUIRED");
        }
    }

    private Material resolve(UUID user, UUID favorite, Stamp stamp, Evidence evidence, boolean withContext, String sourceKeys) {
        var dataset = stamp.dataset();
        if (evidence.datasetId() == null || evidence.lemmaKey() == null || evidence.entryKey() == null
                || evidence.senseKey() == null || evidence.lemmaMethod() == null
                || !METHODS.contains(evidence.lemmaMethod())) {
            return new Blocked(stamp, evidence, "UNVERIFIED_FAVORITE");
        }
        if (!dataset.id().equals(evidence.datasetId())) return new Blocked(stamp, evidence, "DICTIONARY_IDENTITY_UNMAPPED");
        if (!dataset.provider().equals(evidence.provider()) || !dataset.version().equals(evidence.version())
                || !dataset.version().equals(evidence.datasetVersion())
                || !dataset.normalization().equals(evidence.normalization())) {
            return new Blocked(stamp, evidence, "UNVERIFIED_FAVORITE");
        }

        var entries = lexicon.entries(dataset, evidence.lemmaKey());
        var saved = entries.stream().filter(entry -> entry.key().equals(evidence.entryKey())).findFirst().orElse(null);
        String surface = normalize(evidence.firstSurface());
        if (saved == null || !Objects.equals(saved.headword(), evidence.lemma()) || surface == null
                || !(evidence.lemmaKey().equals(surface) || lexicon.trustedForm(dataset, surface, saved.id()))) {
            return new Blocked(stamp, evidence, "UNVERIFIED_FAVORITE");
        }
        var byEntry = lexicon.senses(dataset, evidence.lemmaKey()).stream().collect(Collectors.groupingBy(Sense::entryId));
        var ordered = new ArrayList<Sense>();
        for (var entry : entries) {
            var senses = byEntry.remove(entry.id());
            ReviewLexicon.require(senses != null && !senses.isEmpty(), "DICTIONARY_EMPTY_ENTRY");
            senses.sort(Comparator.comparingInt(Sense::order));
            for (int i = 0; i < senses.size(); i++) {
                ReviewLexicon.require(senses.get(i).order() == i, "DICTIONARY_SENSE_ORDER");
            }
            ordered.addAll(senses);
        }
        ReviewLexicon.require(byEntry.isEmpty(), "DICTIONARY_SENSE_ORPHAN");
        if (ordered.stream().noneMatch(sense -> sense.entryId().equals(saved.id()) && sense.key().equals(evidence.senseKey()))) {
            return new Blocked(stamp, evidence, "UNVERIFIED_FAVORITE");
        }
        var usable = ordered.stream().filter(sense -> A1Rules.readable(sense.zh())).toList();
        if (usable.isEmpty()) return new Blocked(stamp, evidence, "NO_READABLE_MEANING");
        var first = entries.getFirst();
        Example example = withContext ? examples(user, favorite, dataset, evidence,
                entries.stream().map(ReviewLexicon.Entry::id).toList(), 1, sourceKeys).stream().findFirst().orElse(null) : null;
        return new Ready(stamp, evidence, first.headword(), first.ipa(), ordered, usable,
                sha(List.of(dataset.id(), dataset.contentHash(), evidence, ordered)), example);
    }

    List<Example> feedbackExamples(UUID user, UUID favorite, Ready ready, String sourceKeys) {
        return examples(user, favorite, ready.stamp().dataset(), ready.evidence(),
                ready.legal().stream().map(Sense::entryId).distinct().toList(), 3, sourceKeys);
    }

    private List<Example> examples(UUID user, UUID favorite, ReviewLexicon.Dataset dataset, Evidence evidence,
                                   List<UUID> entries, int limit, String sourceKeys) {
        var selected = InitialSources.keys(sourceKeys);
        String original = normalize(evidence.firstSurface());
        return favorites.examples(user, favorite).stream().filter(ReviewMaterialResolver::validRange).filter(item -> {
            String key = normalize(item.surface());
            return key != null && (key.equals(original) || key.equals(evidence.lemmaKey())
                    || entries.stream().anyMatch(entry -> lexicon.trustedForm(dataset, key, entry)));
        }).sorted(Comparator.comparing(item -> !selected.isEmpty()
                && !selected.contains(InitialSources.key(user, item.bookTitle())))).limit(limit).toList();
    }

    public GroupEligibility.Probe probe() {
        return plans.qualify(probe(input -> true));
    }

    /** The material side of group eligibility. The caller supplies RV-DEV-05's authoritative due evidence. */
    public GroupEligibility.Probe probe(Predicate<GroupEligibility.Input> dueVerified) {
        Objects.requireNonNull(dueVerified);
        return input -> {
            var obligation = input.obligation();
            var material = resolve(obligation.userId(), obligation.favoriteId(), input.activeVersion(), false);
            if (material instanceof Ready ready
                    && (obligation.kind() == Kind.INITIAL || dueVerified.test(input))) {
                return new GroupEligibility.Proof(obligation, Qualification.READY, input.activeVersion(),
                        A1Rules.VERSION, ready.digest());
            }
            if (material instanceof Blocked blocked && (obligation.kind() == Kind.INITIAL
                    || input.task() != null || dueVerified.test(input))) {
                return blockedProof(input, blocked);
            }
            return new GroupEligibility.Proof(null, Qualification.UNCHECKED, input.activeVersion(), A1Rules.VERSION, null);
        };
    }

    GroupEligibility.Proof blockedProof(GroupEligibility.Input input, Blocked blocked) {
        return new GroupEligibility.Proof(input.obligation(), new Qualification(
                com.readict.review.domain.learning.LearningTask.Eligibility.BLOCKED, Set.of(blocked.reason())),
                blocked.stamp().activeVersion(), A1Rules.VERSION, sha(blocked.evidence()));
    }

    boolean evidenceMatches(UUID user, UUID favorite, Evidence evidence) {
        return evidence.equals(favorites.evidence(user, favorite));
    }

    Example example(UUID user, UUID favorite, UUID exampleId) {
        var example = favorites.example(user, favorite, exampleId);
        return validRange(example) ? example : null;
    }

    public static boolean validRange(Example example) {
        if (example == null || !"sentence".equals(example.kind()) || example.sentence() == null
                || example.sentence().isBlank() || example.surface() == null || example.surface().isBlank()
                || example.start() == null || example.end() == null) return false;
        String text = example.sentence();
        int start = example.start();
        int end = example.end();
        return start >= 0 && start < end && end <= text.length() && boundary(text, start) && boundary(text, end)
                && text.substring(start, end).equals(example.surface());
    }

    private static boolean boundary(String text, int index) {
        return index == 0 || index == text.length()
                || !Character.isSurrogatePair(text.charAt(index - 1), text.charAt(index));
    }

    static byte[] exampleDigest(Example example) {
        return HexFormat.of().parseHex(sha(List.of(example.id(), example.sentence(), example.surface(), example.start(), example.end())));
    }

    private static String normalize(String value) {
        if (value == null) return null;
        try {
            return DictionaryJson.normalize(value);
        } catch (DictionaryFailure invalid) {
            return null;
        }
    }

    private static String sha(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(JSON.writeValueAsString(value).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
