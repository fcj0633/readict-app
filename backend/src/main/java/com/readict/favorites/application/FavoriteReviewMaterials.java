package com.readict.favorites.application;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.readict.favorites.infrastructure.persistence.FavoriteRepository;
import org.springframework.stereotype.Component;

import static com.readict.favorites.infrastructure.persistence.FavoriteRepository.id;
import static com.readict.favorites.infrastructure.persistence.FavoriteRepository.text;

@Component
public class FavoriteReviewMaterials {
    private final FavoriteRepository favorites;

    public FavoriteReviewMaterials(FavoriteRepository favorites) {
        this.favorites = favorites;
    }

    public record Evidence(UUID datasetId, String provider, String version, String datasetVersion, String normalization,
                           String lemmaKey, String lemma, String firstSurface, String entryKey, String senseKey,
                           String lemmaMethod) {}
    public record Translation(String text, String provider, Instant translatedAt) {}
    public record Example(UUID id, String kind, String sentence, String surface, Integer start, Integer end,
                          String bookTitle, Translation translation) {
        public Example(UUID id, String kind, String sentence, String surface, Integer start, Integer end) {
            this(id, kind, sentence, surface, start, end, null, null);
        }
    }

    public Evidence evidence(UUID user, UUID favorite) {
        var row = favorites.word(user, favorite, false);
        return row == null ? null : new Evidence(id(row, "dictionary_dataset_id"), text(row, "dictionary_provider"),
                text(row, "dictionary_version"), text(row, "dataset_version"), text(row, "normalization_version"),
                text(row, "lemma_key"), text(row, "lemma"), text(row, "first_surface"), text(row, "entry_key"),
                text(row, "sense_key"), text(row, "lemma_method"));
    }

    public List<Example> examples(UUID user, UUID favorite) {
        return favorites.examples(user, favorite).stream().map(FavoriteReviewMaterials::example).toList();
    }

    public Example example(UUID user, UUID favorite, UUID example) {
        var row = favorites.ownedExample(user, favorite, example);
        return row == null ? null : example(row);
    }

    private static Example example(Map<String, Object> row) {
        var saved = text(row, "translation_snapshot");
        var translation = saved == null || saved.isBlank() ? null : new Translation(saved, text(row, "translation_provider"),
                row.get("translated_at") == null ? null : FavoriteRepository.time(row, "translated_at"));
        return new Example(id(row, "id"), text(row, "context_kind"), text(row, "sentence_snapshot"),
                text(row, "surface_snapshot"), integer(row, "word_start"), integer(row, "word_end"),
                text(row, "book_title_snapshot"), translation);
    }

    private static Integer integer(Map<String, Object> row, String name) {
        return row.get(name) instanceof Number value ? value.intValue() : null;
    }
}
