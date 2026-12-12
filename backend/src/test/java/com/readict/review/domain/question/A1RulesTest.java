package com.readict.review.domain.question;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import com.ibm.icu.lang.UCharacter;
import com.readict.favorites.application.FavoriteReviewMaterials.Example;
import com.readict.review.application.ReviewMaterialResolver;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class A1RulesTest {
    @Test void originalGroupsFitByCodePointWithoutTruncationOrBorrowingPos() {
        String han = new String(Character.toChars(0x20000));
        var kept = sense("unknown", han.repeat(36));
        var trailing = sense("noun", "短");
        var option = A1Rules.compose("target", List.of(sense("adjective", "长".repeat(41)), kept,
                sense("verb", "不合"), sense("verb", han.repeat(36)), trailing));
        assertThat(option.groups()).containsExactly(kept, trailing);
        assertThat(option.length()).isEqualTo(40);
        assertThat(option.anchor()).isEqualTo("noun");
        assertThat(A1Rules.compose("single", List.of(sense("unknown", "短".repeat(40)))).length()).isEqualTo(40);
        assertThat(A1Rules.compose("too-long", List.of(sense("noun", "短".repeat(41))))).isNull();
        assertThat(A1Rules.readable("<b>中文</b>")).isFalse();
        assertThat(A1Rules.readable("中文" + (char) 0xd801)).isFalse();
    }

    @Test void foldingWhitespaceAndBracketKeysMatchTheReferenceContract() {
        assertThat(UCharacter.getUnicodeVersion().getMajor()).isEqualTo(13);
        assertThat(A1Rules.normalized("　Ｓtraße\u001f\u00a0ＦＯＯ　")).isEqualTo("strasse foo");
        assertThat(A1Rules.normalized("Ａ\u200dＢ")).isEqualTo("a\u200db");
        assertThat(A1Rules.keys("收费；要价，【甲，乙】、尾")).contains("收费", "要价", "【甲乙】", "尾")
                .doesNotContain("甲", "乙");
        assertThat(A1Rules.keys("(左，右；末")).containsExactly("(左右末");
        assertThat(A1Rules.keys("x]；右")).contains("x]", "右", "x]右");
    }

    @Test void poolsAndDirectIdentityUseTheEntireTargetAndKeepTheSearchBounded() {
        var legal = new HashMap<String, List<A1Rules.Sense>>();
        legal.put("target", List.of(sense("noun", "骨架"), sense("noun", "隐".repeat(39) + "；冲突")));
        legal.put("near", List.of(sense("noun", "冲突")));
        legal.put("direct", List.of(sense("noun", "直接的")));
        legal.put("alternative", List.of(sense("adjective", "暂时的")));
        legal.put("one", List.of(sense("noun", "桌面")));
        legal.put("two", List.of(sense("noun", "椅子")));
        legal.put("three", List.of(sense("noun", "柜门")));
        legal.put("unknown", List.of(sense("unknown", "无名")));
        var index = new A1Index(legal, Map.of("direct", Set.of("target")));
        var result = index.generate("target", new Random(7), new Random(3));
        assertThat(result.mode()).isEqualTo(A1Index.Mode.SAME_POS);
        assertThat(result.options()).extracting(A1Rules.Option::lemma).containsExactlyInAnyOrder("target", "one", "two", "three");
        assertThat(index.generate("unknown", new Random(8), new Random(9)).mode()).isEqualTo(A1Index.Mode.POS_UNKNOWN_POOL);

        var repeated = new HashMap<String, List<A1Rules.Sense>>();
        for (int i = 0; i <= 200; i++) repeated.put("word" + i, List.of(sense("noun", "同字")));
        var failure = new A1Index(repeated, Map.of()).generate("word1", new Random(5), new Random(6));
        assertThat(failure.reason()).isEqualTo(A1Index.Reason.BUDGET_EXHAUSTED);
        assertThat(failure.visits()).isEqualTo(300);
        assertThat(failure.uniqueVisits()).isEqualTo(200);

        int[] pool = java.util.stream.IntStream.range(0, 400).toArray();
        assertThat(A1Index.prefix(pool, new Random(2))).hasSize(200).doesNotHaveDuplicates()
                .containsExactly(A1Index.prefix(pool, new Random(2)));
        assertThat(pool).isSorted();
    }

    @Test void contextRangeUsesUtf16WithoutCuttingSurrogates() {
        UUID id = UUID.randomUUID();
        String text = "𠀀 fragile";
        assertThat(ReviewMaterialResolver.validRange(new Example(id, "sentence", text, "fragile", 3, 10))).isTrue();
        assertThat(ReviewMaterialResolver.validRange(new Example(id, "sentence", text, text.substring(1, 2), 1, 2))).isFalse();
        assertThat(ReviewMaterialResolver.validRange(new Example(id, "word", text, "fragile", 3, 10))).isFalse();
        assertThat(ReviewMaterialResolver.validRange(new Example(id, "sentence", text, "fragile", 4, 10))).isFalse();
    }

    private static A1Rules.Sense sense(String pos, String text) {
        return new A1Rules.Sense(UUID.randomUUID(), pos, text);
    }
}
