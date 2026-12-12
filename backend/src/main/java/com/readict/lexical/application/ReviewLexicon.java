package com.readict.lexical.application;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import com.readict.lexical.core.BundleValidator;
import com.readict.lexical.core.DictionaryJson;
import com.readict.lexical.core.PhoneticSelection;
import com.readict.lexical.infrastructure.persistence.mapper.DictionaryMapper;
import com.readict.shared.persistence.typehandler.UuidBinaryTypeHandler;
import org.springframework.stereotype.Component;

/** Fixed-dataset lexical projections. Display lookup and its cache have a separate contract. */
@Component
public class ReviewLexicon {
    private static final int PAGE_SIZE = 1000;
    private final DictionaryMapper dictionary;

    public ReviewLexicon(DictionaryMapper dictionary) {
        this.dictionary = dictionary;
    }

    public record Counts(long entries, long senses, long forms) {}
    public record Dataset(UUID id, String contentHash, String version, String normalization,
                          String policy, String provider, Counts counts) {}
    public record Stamp(Dataset dataset, long activeVersion) {}
    public record Entry(UUID id, String key, String lemma, String headword, long sourceOrdinal,
                        int sectionOrder, int componentOrder, String method, String ipa) {}
    public record Sense(UUID id, UUID entryId, String key, int order, String pos, String rawPos, String zh) {}
    public record Form(String surface, UUID entryId, String relation, boolean trusted) {}

    public static final Comparator<Entry> ENTRY_ORDER = Comparator.comparingLong(Entry::sourceOrdinal)
            .thenComparingInt(Entry::sectionOrder).thenComparingInt(Entry::componentOrder)
            .thenComparing(entry -> entry.id().toString());
    public static final Comparator<Sense> SENSE_ORDER = Comparator.comparingInt(Sense::order)
            .thenComparing(sense -> sense.id().toString());

    public Stamp active() {
        return stamp(dictionary.reviewActive());
    }

    /** Caller holds the account and user coordination locks. */
    public Stamp lockActive() {
        Long version = dictionary.lockActiveVersionForShare();
        Stamp current = active();
        require(version != null && current.activeVersion() == version, "DICTIONARY_STALE");
        return current;
    }

    public Dataset dataset(UUID id) {
        var row = dictionary.dataset(bytes(id));
        require(row != null, "DICTIONARY_NOT_READY");
        return dataset(id, row);
    }

    public List<Entry> entries(Dataset dataset, String lemma) {
        List<Entry> result = new ArrayList<>();
        entries(dataset, lemma, result::add);
        return result.stream().sorted(ENTRY_ORDER).toList();
    }

    public List<Sense> senses(Dataset dataset, String lemma) {
        List<Sense> result = new ArrayList<>();
        senses(dataset, lemma, result::add);
        return result;
    }

    public boolean trustedForm(Dataset dataset, String surface, UUID entry) {
        var result = dictionary.reviewForms(bytes(dataset.id()), surface, bytes(entry), null, null, null, PAGE_SIZE);
        return result.stream().map(ReviewLexicon::form).anyMatch(Form::trusted);
    }

    public long entries(Dataset dataset, String lemma, Consumer<Entry> consumer) {
        byte[] after = null;
        long count = 0;
        while (true) {
            var rows = dictionary.reviewEntries(bytes(dataset.id()), lemma, after, PAGE_SIZE);
            for (var row : rows) {
                consumer.accept(entry(row));
                after = (byte[]) row.get("id");
            }
            count += rows.size();
            if (rows.size() < PAGE_SIZE) return count;
        }
    }

    public long senses(Dataset dataset, String lemma, Consumer<Sense> consumer) {
        byte[] after = null;
        long count = 0;
        while (true) {
            var rows = dictionary.reviewSenses(bytes(dataset.id()), lemma, after, PAGE_SIZE);
            for (var row : rows) {
                consumer.accept(sense(row));
                after = (byte[]) row.get("id");
            }
            count += rows.size();
            if (rows.size() < PAGE_SIZE) return count;
        }
    }

    public long forms(Dataset dataset, Consumer<Form> consumer) {
        Form after = null;
        long count = 0;
        while (true) {
            var rows = dictionary.reviewForms(bytes(dataset.id()), null, null, after == null ? null : after.surface(),
                    after == null ? null : bytes(after.entryId()), after == null ? null : after.relation(), PAGE_SIZE);
            for (var row : rows) {
                after = form(row);
                consumer.accept(after);
            }
            count += rows.size();
            if (rows.size() < PAGE_SIZE) return count;
        }
    }

    private static Stamp stamp(Map<String, Object> row) {
        require(row != null && row.get("dataset_id") != null, "DICTIONARY_NOT_CONFIGURED");
        UUID id = uuid(row, "dataset_id");
        return new Stamp(dataset(id, row), number(row, "version").longValue());
    }

    private static Dataset dataset(UUID id, Map<String, Object> row) {
        require("READY".equals(row.get("status")), "DICTIONARY_NOT_READY");
        var manifest = DictionaryJson.parse((String) row.get("manifest"));
        require(BundleValidator.supported(manifest) && id.toString().equals(manifest.path("datasetId").asText())
                && Objects.equals(row.get("dataset_version"), manifest.path("datasetVersion").asText())
                && Objects.equals(row.get("content_hash"), manifest.path("contentHash").asText()),
                "DICTIONARY_MANIFEST_MISMATCH");
        var counts = manifest.path("counts");
        var expected = new Counts(counts.path("entries").asLong(-1), counts.path("senses").asLong(-1),
                counts.path("forms").asLong(-1));
        require(expected.entries() > 0 && expected.senses() >= expected.entries() && expected.forms() >= 0,
                "DICTIONARY_MANIFEST_MISMATCH");
        return new Dataset(id, manifest.path("contentHash").asText(), manifest.path("datasetVersion").asText(),
                manifest.path("normalizationVersion").asText(), manifest.path("policyVersion").asText(),
                manifest.path("provider").asText(), expected);
    }

    private static Entry entry(Map<String, Object> row) {
        UUID id = uuid(row, "id");
        String lemma = (String) row.get("lemma_key");
        String key = (String) row.get("entry_key");
        String headword = (String) row.get("headword");
        String method = (String) row.get("lemma_method");
        require(id.toString().equals(row.get("json_id")) && key.equals(row.get("json_key"))
                && headword.equals(row.get("json_headword")) && lemma.equals(row.get("json_lemma"))
                && "SOURCE_HEADWORD".equals(method) && matched(row, "order_matches"),
                "DICTIONARY_ENTRY_MISMATCH");
        String ipa = row.get("metadata") instanceof String metadata ? PhoneticSelection.ipa(DictionaryJson.parse(metadata)) : null;
        return new Entry(id, key, lemma, headword, number(row, "source_ordinal").longValue(),
                number(row, "section_order").intValue(), number(row, "component_order").intValue(), method, ipa);
    }

    private static Sense sense(Map<String, Object> row) {
        UUID id = uuid(row, "id");
        UUID entry = uuid(row, "entry_id");
        String key = (String) row.get("sense_key");
        require(id.toString().equals(row.get("json_id")) && entry.toString().equals(row.get("json_entry"))
                && key != null && !key.isBlank() && matched(row, "zh_matches") && matched(row, "order_pos_matches"),
                "DICTIONARY_SENSE_MISMATCH");
        int order = number(row, "provider_order").intValue();
        require(("p" + order).equals(key), "DICTIONARY_SENSE_MISMATCH");
        String pos = (String) row.get("pos");
        String raw = (String) row.get("raw_pos");
        return new Sense(id, entry, key, order, pos, "null".equals(raw) ? null : raw, (String) row.get("zh"));
    }

    private static Form form(Map<String, Object> row) {
        UUID entry = uuid(row, "entry_id");
        String relation = (String) row.get("relation");
        boolean trusted = matched(row, "identity_confirmed");
        int priority = number(row, "priority").intValue();
        require(entry.toString().equals(row.get("json_entry")) && matched(row, "surface_matches")
                && matched(row, "form_matches") && (trusted
                ? "INFLECTION".equals(relation) && (priority == 10 || priority == 20)
                : ("NAVIGATION".equals(relation) || "REDIRECT".equals(relation)) && priority == 30),
                "DICTIONARY_FORM_MISMATCH");
        return new Form((String) row.get("surface_key"), entry, relation, trusted);
    }

    private static boolean matched(Map<String, Object> row, String key) {
        return Boolean.TRUE.equals(row.get(key)) || row.get(key) instanceof Number n && n.intValue() == 1;
    }

    private static Number number(Map<String, Object> row, String key) {
        return (Number) row.get(key);
    }

    private static UUID uuid(Map<String, Object> row, String key) {
        return UuidBinaryTypeHandler.decode((byte[]) row.get(key));
    }

    private static byte[] bytes(UUID id) {
        return UuidBinaryTypeHandler.encode(id);
    }

    public static void require(boolean condition, String reason) {
        if (!condition) throw new Unavailable(reason);
    }

    public static final class Unavailable extends RuntimeException {
        public Unavailable(String reason) { super(reason); }
    }
}
