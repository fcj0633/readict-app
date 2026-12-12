package com.readict.review.application;

import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.readict.review.application.ReviewCommand.Action;
import com.readict.review.application.ReviewCommand.Operation;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class ReviewCommandTest {
    private static final UUID REQUEST = UUID.randomUUID();
    private static final UUID TARGET = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");

    @Test
    void fingerprintMatchesIndependentGoldenVectorAndIgnoresMapOrderAndRequestId() {
        var first = new LinkedHashMap<String, Long>();
        first.put("slotRevision", 2L);
        first.put("attemptRevision", 1L);
        first.put("answerRevision", 3L);
        var second = new LinkedHashMap<String, Long>();
        second.put("answerRevision", 3L);
        second.put("slotRevision", 2L);
        second.put("attemptRevision", 1L);

        var expected = HexFormat.of().parseHex("76f01c35c7453dac0927a915a1082b2c6178479adbe1215fa46bd19325903ab7");
        assertThat(new ReviewCommand(REQUEST, Operation.SUBMIT, TARGET, first).fingerprint()).containsExactly(expected);
        assertThat(new ReviewCommand(UUID.randomUUID(), Operation.SUBMIT, TARGET, second).fingerprint())
                .containsExactly(expected);
        assertThat(new ReviewCommand(REQUEST, Operation.CORRECT, TARGET, first).fingerprint()).isNotEqualTo(expected);
        assertThat(new ReviewCommand(REQUEST, Operation.SUBMIT, UUID.randomUUID(), first).fingerprint())
                .isNotEqualTo(expected);
        first.put("answerRevision", 4L);
        assertThat(new ReviewCommand(REQUEST, Operation.SUBMIT, TARGET, first).fingerprint()).isNotEqualTo(expected);
    }

    @Test
    void normalizesOptionalNullAndRejectsTransportOrAmbiguousBusinessFields() {
        var absent = Map.of("slotRevision", 2L, "attemptRevision", 1L, "action", Action.KNOW);
        var explicit = new HashMap<String, Object>(absent);
        explicit.put("optionId", null);
        assertThat(new ReviewCommand(REQUEST, Operation.REVEAL, TARGET, absent).fingerprint())
                .containsExactly(new ReviewCommand(REQUEST, Operation.REVEAL, TARGET, explicit).fingerprint());

        explicit.put("optionId", UUID.randomUUID());
        assertThatIllegalArgumentException().isThrownBy(() -> new ReviewCommand(REQUEST, Operation.REVEAL, TARGET, explicit));
        assertThatIllegalArgumentException().isThrownBy(() -> new ReviewCommand(REQUEST, Operation.START, null,
                Map.of("kind", "DUE", "expectedUserVersion", 1L, "scanToken", "transport-only")));
        assertThatIllegalArgumentException().isThrownBy(() -> new ReviewCommand(REQUEST, Operation.PAUSE, TARGET,
                Map.of("expectedGroupRevision", -1L)));
    }
}
