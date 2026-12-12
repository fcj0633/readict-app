package com.readict.review.application;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.text.Normalizer2;
import com.readict.lexical.core.BundleValidator;
import com.readict.lexical.core.DictionaryJson;
import com.readict.review.domain.question.A1Index;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/** Reconstructs the documented checker from the formal bundle, independently of the Java index and composer. */
final class A1FrozenSamples {
    private record Group(UUID id, String pos, String text) {}
    private record Display(List<Group> groups, String pos, String text) {}
    private record Sample(String id, String split, String lemma) {}
    private static final Pattern SPACE = Pattern.compile("[\\x09-\\x0d\\x1c-\\x20\\x85\\xa0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000]+");
    private static final Pattern BAD = Pattern.compile("<\\s*/?\\s*[A-Za-z][^>]*>|[\\p{Cc}\\p{Cf}\\p{Cs}\\u2028\\u2029]",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern HAN = Pattern.compile("[\\u3400-\\u9fff\\x{20000}-\\x{323af}\\uf900-\\ufaff]");
    private final Map<String, List<Group>> senses = new HashMap<>();
    private final Map<String, Set<String>> inflections = new HashMap<>();
    private final Map<String, Display> display = new HashMap<>();
    private final Map<String, Set<String>> fullKeys = new HashMap<>();

    A1FrozenSamples(Path bundle) {
        Map<String, String> entries = new HashMap<>();
        BundleValidator.rows(bundle.resolve("entries.jsonl"),
                row -> entries.put(field(row, "entryId"), field(row, "lemmaKey")));
        BundleValidator.rows(bundle.resolve("senses.jsonl"), row -> {
            String lemma = entries.get(field(row, "entryId"));
            assertThat(lemma).isNotNull();
            var group = new Group(UUID.fromString(field(row, "senseId")), field(row, "pos"), field(row, "zh"));
            senses.computeIfAbsent(lemma, ignored -> new ArrayList<>()).add(group);
        });
        BundleValidator.rows(bundle.resolve("forms.jsonl"), row -> {
            if (row.path("identityConfirmed").asBoolean() && "INFLECTION".equals(field(row, "relation"))) {
                inflections.computeIfAbsent(field(row, "surfaceKey"), ignored -> new HashSet<>())
                        .add(entries.get(field(row, "entryId")));
            }
        });
    }

    Map<String, Object> verify(Path experiment, A1Index actual) throws Exception {
        Path second = experiment.resolve("results/20261210-02");
        List<Sample> previous = read(experiment.resolve("results/20261209-01/sample-identities.jsonl"))
                .stream().filter(sample -> "eval".equals(sample.split())).toList();
        List<Sample> uniform = read(second.resolve("uniform-samples.jsonl"));
        var summary = DictionaryJson.parse(Files.readString(second.resolve("sampling-summary.json")));
        Set<String> repeatIds = new HashSet<>();
        for (var id : summary.path("repeatSampleIds")) repeatIds.add(id.asText());
        List<Sample> repeat = uniform.stream().filter(sample -> repeatIds.contains(sample.id())).toList();
        assertThat(previous).hasSize(100);
        assertThat(uniform).hasSize(1000);
        assertThat(repeat).hasSize(30);
        assertThat(actual.lemmaCount()).isEqualTo(senses.size());
        var oldResult = replay(previous, actual, 20261209);
        var newResult = replay(uniform, actual, 20261209);
        assertThat(oldResult.generated()).isGreaterThanOrEqualTo(80);
        assertThat(newResult.generated()).isGreaterThanOrEqualTo(800);
        return Map.of("old", oldResult, "uniform", newResult, "repeat20261210", replay(repeat, actual, 20261210),
                "repeat20261211", replay(repeat, actual, 20261211), "semanticStatus", "NOT_EVALUATED", "errors", 0);
    }

    record Counts(int checked, int generated, Map<A1Index.Reason, Integer> fallbacks, long generatorMicros) {}

    private Counts replay(List<Sample> inputs, A1Index actual, long seed) {
        int generated = 0;
        long nanos = 0;
        var reasons = new java.util.EnumMap<A1Index.Reason, Integer>(A1Index.Reason.class);
        for (var input : inputs) {
            String target = input.lemma();
            long mixed = seed ^ input.id().hashCode();
            long started = System.nanoTime();
            var result = actual.generate(target, new Random(mixed), new Random(mixed ^ 0x974b28cL));
            nanos += System.nanoTime() - started;
            // Compare all generated and degraded sample outcomes, leaving every original sample in its denominator.
            check(target, result);
            if (result.generated()) generated++;
            else reasons.merge(result.reason(), 1, Integer::sum);
        }
        return new Counts(inputs.size(), generated, reasons, nanos / 1000);
    }

    private void check(String target, A1Index.Result result) {
        Display expected = display(target);
        if (expected.groups().isEmpty()) {
            assertThat(result.reason()).as(target).isEqualTo(senses.get(target).stream().anyMatch(g -> readable(g.text()))
                    ? A1Index.Reason.NO_GROUP_WITHIN_BUDGET : A1Index.Reason.NO_READABLE_MEANING);
            return;
        }
        if (ambiguous(target)) {
            assertThat(result.reason()).as(target).isEqualTo(A1Index.Reason.DISPLAY_AMBIGUOUS);
            return;
        }
        assertThat(result.mode()).isEqualTo("unknown".equals(expected.pos())
                ? A1Index.Mode.POS_UNKNOWN_POOL : A1Index.Mode.SAME_POS);
        assertThat(result.visits()).isBetween(1, 300);
        assertThat(result.uniqueVisits()).isBetween(1, 200);
        if (!result.generated()) {
            assertThat(result.reason()).isEqualTo(result.poolSize() <= 200
                    ? A1Index.Reason.POOL_EXHAUSTED : A1Index.Reason.BUDGET_EXHAUSTED);
            assertThat(result.visits()).isEqualTo(Math.min(result.poolSize(), 100) + Math.min(result.poolSize(), 200));
            assertThat(result.options()).isEmpty();
            return;
        }
        assertThat(result.options()).hasSize(4);
        var used = new HashSet<String>();
        var texts = new HashSet<String>();
        var distractorKeys = new HashSet<String>();
        var against = fullKeys.computeIfAbsent(target, lemma -> keys(senses.get(lemma)));
        for (var option : result.options()) {
            String lemma = option.lemma();
            var expectedOption = display(lemma);
            assertThat(expectedOption.groups()).isNotEmpty();
            assertThat(option.groups().stream().map(group -> new Group(group.id(), group.pos(), group.zh())).toList())
                    .containsExactlyElementsOf(expectedOption.groups());
            assertThat(option.anchor()).isEqualTo(expectedOption.pos());
            assertThat(option.text()).isEqualTo(expectedOption.text());
            assertThat(option.text().codePoints().count()).isLessThanOrEqualTo(40);
            assertThat(used.add(lemma)).isTrue();
            assertThat(texts.add(option.text())).isTrue();
            if (target.equals(lemma)) continue;
            if (result.mode() == A1Index.Mode.SAME_POS) assertThat(expected.pos()).isEqualTo(expectedOption.pos());
            assertThat(ambiguous(lemma) || linked(target, lemma) || linked(lemma, target)).as(lemma).isFalse();
            var keys = keys(expectedOption.groups());
            assertThat(Collections.disjoint(keys, against)).as("%s conflicts with target %s", lemma, target).isTrue();
            assertThat(Collections.disjoint(keys, distractorKeys)).as("%s conflicts with another option", lemma).isTrue();
            distractorKeys.addAll(keys);
            long length = expected.text().codePoints().count();
            long window = result.round() == 1 ? Math.max(4, (long) Math.ceil(length * .5)) : Math.max(8, length);
            assertThat(Math.abs(expectedOption.text().codePoints().count() - length)).isLessThanOrEqualTo(window);
        }
        assertThat(used).contains(target);
    }

    private Display display(String lemma) {
        return display.computeIfAbsent(lemma, key -> {
            var groups = new ArrayList<Group>();
            var seen = new HashSet<String>();
            var text = new java.util.StringJoiner(" / ");
            for (var group : senses.get(key)) {
                if (!readable(group.text()) || !seen.add(normalized(group.text()))) continue;
                long joined = text.toString().codePoints().count() + group.text().codePoints().count()
                        + (groups.isEmpty() ? 0 : 3);
                if (joined <= 40) {
                    groups.add(group);
                    text.add(group.text());
                }
            }
            return new Display(groups, groups.stream().map(Group::pos).filter(pos -> !"unknown".equals(pos))
                    .findFirst().orElse("unknown"), text.toString());
        });
    }

    private boolean ambiguous(String lemma) {
        return inflections.getOrDefault(lemma, Set.of()).stream().anyMatch(other -> !lemma.equals(other));
    }

    private boolean linked(String from, String to) { return inflections.getOrDefault(from, Set.of()).contains(to); }

    private static Set<String> keys(List<Group> groups) {
        var result = new HashSet<String>();
        for (var group : groups) {
            String text = normalized(group.text());
            result.add(text.replaceAll("[ ;,、]", ""));
            var ends = new StringBuilder();
            int start = 0;
            for (int index = 0; index < text.length(); index++) {
                char symbol = text.charAt(index);
                int open = "([{【".indexOf(symbol);
                if (open >= 0) ends.append(")]}】".charAt(open));
                else if (!ends.isEmpty() && symbol == ends.charAt(ends.length() - 1)) ends.setLength(ends.length() - 1);
                if (ends.isEmpty() && ";,、".indexOf(symbol) >= 0) {
                    result.add(text.substring(start, index).replaceAll("[ ;,、]", ""));
                    start = index + 1;
                }
            }
            result.add(text.substring(start).replaceAll("[ ;,、]", ""));
        }
        result.remove("");
        return result;
    }

    private static boolean readable(String text) { return HAN.matcher(text).find() && !BAD.matcher(text).find(); }

    private static String normalized(String text) {
        return SPACE.matcher(UCharacter.foldCase(Normalizer2.getNFKCInstance().normalize(text), true)).replaceAll(" ").strip();
    }

    private static List<Sample> read(Path path) {
        List<Sample> result = new ArrayList<>();
        Consumer<JsonNode> append = row -> result.add(new Sample(field(row, "sampleId"), field(row, "split"), field(row, "lemmaKey")));
        BundleValidator.rows(path, append);
        return result;
    }

    private static String field(JsonNode row, String name) { return row.path(name).asText(); }
}
