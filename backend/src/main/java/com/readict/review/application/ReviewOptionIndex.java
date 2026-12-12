package com.readict.review.application;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.readict.lexical.application.ReviewLexicon;
import com.readict.lexical.application.ReviewLexicon.Dataset;
import com.readict.lexical.application.ReviewLexicon.Entry;
import com.readict.lexical.application.ReviewLexicon.Sense;
import com.readict.review.domain.question.A1Index;
import com.readict.review.domain.question.A1Rules;
import org.springframework.stereotype.Component;

import static com.readict.lexical.application.ReviewLexicon.require;

@Component
public class ReviewOptionIndex {
    private final ReviewLexicon lexicon;
    private Indexed current;
    private boolean building;

    public ReviewOptionIndex(ReviewLexicon lexicon) {
        this.lexicon = lexicon;
    }

    private record Indexed(Dataset dataset, A1Index index) {}

    /** The first caller builds outside the write transaction. Other misses can retry the same slot. */
    public A1Index forDataset(Dataset dataset) {
        synchronized (this) {
            if (current != null && current.dataset().equals(dataset)) return current.index();
            if (building) throw new ReviewLexicon.Unavailable("REVIEW_INDEX_BUILDING");
            current = null;
            building = true;
        }
        try {
            A1Index index = build(dataset);
            synchronized (this) {
                current = new Indexed(dataset, index);
            }
            return index;
        } finally {
            synchronized (this) {
                building = false;
            }
        }
    }

    private A1Index build(Dataset dataset) {
        Map<UUID, Entry> entries = new HashMap<>();
        Map<UUID, List<Sense>> senses = new HashMap<>();
        Map<String, List<A1Rules.Sense>> legal = new HashMap<>();
        Map<String, Set<String>> trusted = new HashMap<>();
        long entryCount = lexicon.entries(dataset, null, row -> require(entries.put(row.id(), row) == null,
                "DICTIONARY_DUPLICATE_ENTRY"));
        long senseCount = lexicon.senses(dataset, null, row -> {
            require(entries.containsKey(row.entryId()), "DICTIONARY_SENSE_ORPHAN");
            senses.computeIfAbsent(row.entryId(), id -> new ArrayList<>()).add(row);
        });
        for (var entry : entries.values().stream().sorted(ReviewLexicon.ENTRY_ORDER).toList()) {
            var source = senses.remove(entry.id());
            require(source != null && !source.isEmpty(), "DICTIONARY_EMPTY_ENTRY");
            source.sort(ReviewLexicon.SENSE_ORDER);
            var groups = legal.computeIfAbsent(entry.lemma(), key -> new ArrayList<>());
            for (int i = 0; i < source.size(); i++) {
                var sense = source.get(i);
                require(sense.order() == i, "DICTIONARY_SENSE_ORDER");
                groups.add(new A1Rules.Sense(sense.id(), sense.pos(), sense.zh()));
            }
        }
        long formCount = lexicon.forms(dataset, row -> {
            var target = entries.get(row.entryId());
            require(target != null, "DICTIONARY_FORM_ORPHAN");
            if (row.trusted()) trusted.computeIfAbsent(row.surface(), key -> new HashSet<>()).add(target.lemma());
        });
        require(dataset.counts().equals(new ReviewLexicon.Counts(entryCount, senseCount, formCount))
                && dataset.equals(lexicon.dataset(dataset.id())), "DICTIONARY_INDEX_COUNTS");
        return new A1Index(legal, trusted);
    }
}
