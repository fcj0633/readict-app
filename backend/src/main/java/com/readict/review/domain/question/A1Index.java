package com.readict.review.domain.question;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.random.RandomGenerator;

import com.readict.review.domain.question.A1Rules.Option;
import com.readict.review.domain.question.A1Rules.Sense;

/** Shared immutable option metadata and integer pools for one READY dictionary dataset. */
public final class A1Index {
    public enum Reason { NO_READABLE_MEANING, NO_GROUP_WITHIN_BUDGET, DISPLAY_AMBIGUOUS, POOL_EXHAUSTED, BUDGET_EXHAUSTED }
    public enum Mode { SAME_POS, POS_UNKNOWN_POOL }
    public record Result(List<Option> options, Reason reason, Mode mode, int poolSize, int uniqueVisits,
                         int visits, int round) {
        public Result { options = List.copyOf(options); }
        public boolean generated() { return reason == null; }
    }
    private record Word(Option option, Set<String> fullKeys, Set<String> displayKeys, boolean readable) {}

    private final List<Word> words;
    private final Map<String, Integer> byLemma;
    private final Map<String, Set<String>> trusted;
    private final Map<String, int[]> posPools;
    private final int[] generalPool;

    public A1Index(Map<String, List<Sense>> legal, Map<String, Set<String>> trustedForms) {
        Map<String, Set<String>> edges = new HashMap<>();
        trustedForms.forEach((surface, lemmas) -> edges.put(surface, Set.copyOf(lemmas)));
        trusted = Map.copyOf(edges);
        Map<String, Integer> ids = new HashMap<>();
        List<Word> indexed = new ArrayList<>(legal.size());
        Map<String, List<Integer>> pos = new HashMap<>();
        List<Integer> general = new ArrayList<>();
        for (String lemma : legal.keySet().stream().sorted(A1Index::compareCodePoints).toList()) {
            var senses = legal.get(lemma);
            var option = A1Rules.compose(lemma, senses);
            int id = indexed.size();
            ids.put(lemma, id);
            indexed.add(new Word(option, A1Rules.keysOf(senses),
                    option == null ? Set.of() : A1Rules.keysOf(option.groups()),
                    option != null || senses.stream().anyMatch(sense -> A1Rules.readable(sense.zh()))));
            if (option != null) {
                general.add(id);
                if (!"unknown".equals(option.anchor())) pos.computeIfAbsent(option.anchor(), key -> new ArrayList<>()).add(id);
            }
        }
        words = List.copyOf(indexed);
        byLemma = Map.copyOf(ids);
        generalPool = integers(general);
        Map<String, int[]> pools = new HashMap<>();
        pos.forEach((key, pool) -> pools.put(key, integers(pool)));
        posPools = Map.copyOf(pools);
    }

    public int lemmaCount() { return words.size(); }

    public Result generate(String lemma, RandomGenerator candidates, Random optionOrder) {
        var target = words.get(Objects.requireNonNull(byLemma.get(lemma), "Missing indexed lemma"));
        if (target.option() == null) {
            return new Result(List.of(), target.readable() ? Reason.NO_GROUP_WITHIN_BUDGET
                    : Reason.NO_READABLE_MEANING, null, 0, 0, 0, 0);
        }
        if (ambiguous(lemma)) return new Result(List.of(), Reason.DISPLAY_AMBIGUOUS, null, 0, 0, 0, 0);
        boolean unknown = "unknown".equals(target.option().anchor());
        Mode mode = unknown ? Mode.POS_UNKNOWN_POOL : Mode.SAME_POS;
        int[] pool = unknown ? generalPool : posPools.get(target.option().anchor());
        int[] prefix = prefix(pool, candidates);
        int visits = 0;
        int unique = 0;
        for (int round = 1; round <= 2; round++) {
            var selected = new ArrayList<Word>(3);
            int limit = Math.min(prefix.length, round == 1 ? 100 : 200);
            int length = target.option().length();
            int window = round == 1 ? Math.max(4, (length + 1) / 2) : Math.max(8, length);
            for (int i = 0; i < limit; i++) {
                visits++;
                unique = Math.max(unique, i + 1);
                var option = words.get(prefix[i]);
                if (allowed(target, option, window, selected)) selected.add(option);
                if (selected.size() == 3) {
                    var options = new ArrayList<Option>(4);
                    options.add(target.option());
                    selected.forEach(word -> options.add(word.option()));
                    Collections.shuffle(options, optionOrder);
                    check(target, mode, window, options);
                    return new Result(options, null, mode, pool.length, unique, visits, round);
                }
            }
        }
        return new Result(List.of(), pool.length <= 200 ? Reason.POOL_EXHAUSTED : Reason.BUDGET_EXHAUSTED,
                mode, pool.length, unique, visits, 2);
    }

    private boolean allowed(Word target, Word candidate, int window, List<Word> selected) {
        String wanted = target.option().lemma();
        String other = candidate.option().lemma();
        return !wanted.equals(other) && !target.option().text().equals(candidate.option().text())
                && !direct(wanted, other) && !ambiguous(other)
                && Math.abs(target.option().length() - candidate.option().length()) <= window
                && Collections.disjoint(target.fullKeys(), candidate.displayKeys())
                && selected.stream().allMatch(word -> !word.option().text().equals(candidate.option().text())
                        && Collections.disjoint(word.displayKeys(), candidate.displayKeys()));
    }

    private boolean ambiguous(String lemma) {
        return trusted.getOrDefault(lemma, Set.of()).stream().anyMatch(other -> !lemma.equals(other));
    }

    private boolean direct(String left, String right) {
        return trusted.getOrDefault(left, Set.of()).contains(right) || trusted.getOrDefault(right, Set.of()).contains(left);
    }

    private void check(Word target, Mode mode, int window, List<Option> options) {
        var lemmas = new HashSet<String>();
        var display = new HashSet<String>();
        var distractors = new ArrayList<Word>(3);
        boolean valid = options.size() == 4;
        for (var option : options) {
            valid &= lemmas.add(option.lemma()) && display.add(option.text()) && option.length() <= A1Rules.BUDGET
                    && option.length() == A1Rules.length(option.text())
                    && String.join(" / ", option.groups().stream().map(Sense::zh).toList()).equals(option.text())
                    && (mode == Mode.POS_UNKNOWN_POOL || target.option().anchor().equals(option.anchor()));
            if (!target.option().lemma().equals(option.lemma())) {
                var word = words.get(byLemma.get(option.lemma()));
                valid &= allowed(target, word, window, distractors);
                distractors.add(word);
            }
        }
        if (!valid || distractors.size() != 3) throw new IllegalStateException("FINAL_CHECK_FAILED");
    }

    static int[] prefix(int[] pool, RandomGenerator random) {
        var swaps = new HashMap<Integer, Integer>();
        var result = new int[Math.min(pool.length, 200)];
        for (int i = 0; i < result.length; i++) {
            int j = i + random.nextInt(pool.length - i);
            int first = swaps.getOrDefault(i, i);
            result[i] = pool[swaps.getOrDefault(j, j)];
            if (i != j) swaps.put(j, first);
            swaps.remove(i);
        }
        return result;
    }

    private static int[] integers(List<Integer> values) {
        return values.stream().mapToInt(Integer::intValue).toArray();
    }

    private static int compareCodePoints(String left, String right) {
        int i = 0;
        int j = 0;
        while (i < left.length() && j < right.length()) {
            int a = left.codePointAt(i);
            int b = right.codePointAt(j);
            if (a != b) return Integer.compare(a, b);
            i += Character.charCount(a);
            j += Character.charCount(b);
        }
        return Integer.compare(left.length() - i, right.length() - j);
    }
}
