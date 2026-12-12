package com.readict.review.domain.question;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.text.Normalizer2;

public final class A1Rules {
    public static final String VERSION = "A1-40-unicode13-v1";
    public static final int BUDGET = 40;
    private static final String SEPARATOR = " / ";
    private static final String SEPARATORS = ";,、";
    private static final String OPEN = "([{【";
    private static final String CLOSE = ")]}】";
    private static final Normalizer2 NFKC = Normalizer2.getNFKCInstance();
    private static final Pattern HTML = Pattern.compile("<[\\s\\x1c-\\x1f]*/?[\\s\\x1c-\\x1f]*[a-zA-Z][^>]*>",
            Pattern.UNICODE_CHARACTER_CLASS);

    private A1Rules() {}

    public record Sense(UUID id, String pos, String zh) {}
    public record Option(String lemma, List<Sense> groups, String anchor, String text, int length) {
        public Option { groups = List.copyOf(groups); }
    }

    public static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    public static boolean readable(String text) {
        if (text == null || HTML.matcher(text).find()) return false;
        boolean han = false;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            int category = UCharacter.getType(cp);
            if (category == UCharacter.CONTROL || category == UCharacter.FORMAT
                    || category == UCharacter.SURROGATE || cp == 0x2028 || cp == 0x2029) return false;
            han |= cp >= 0x3400 && cp <= 0x9fff || cp >= 0x20000 && cp <= 0x323af
                    || cp >= 0xf900 && cp <= 0xfaff;
            i += Character.charCount(cp);
        }
        return han;
    }

    private static boolean pythonSpace(int cp) {
        return cp >= 0x09 && cp <= 0x0d || cp >= 0x1c && cp <= 0x20 || cp == 0x85 || cp == 0xa0
                || cp == 0x1680 || cp >= 0x2000 && cp <= 0x200a || cp == 0x2028 || cp == 0x2029
                || cp == 0x202f || cp == 0x205f || cp == 0x3000;
    }

    public static String normalized(String text) {
        String folded = UCharacter.foldCase(NFKC.normalize(text), true);
        StringBuilder result = new StringBuilder(folded.length());
        boolean spacer = false;
        for (int i = 0; i < folded.length();) {
            int cp = folded.codePointAt(i);
            if (pythonSpace(cp)) {
                spacer = !result.isEmpty();
            } else {
                if (spacer) result.append(' ');
                result.appendCodePoint(cp);
                spacer = false;
            }
            i += Character.charCount(cp);
        }
        return result.toString();
    }

    public static Set<String> keys(String text) {
        var normalized = normalized(text);
        var keys = new HashSet<String>();
        var brackets = new ArrayDeque<Character>();
        var whole = new StringBuilder(normalized.length());
        var segment = new StringBuilder();
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            int bracket = OPEN.indexOf(ch);
            if (bracket >= 0) brackets.push(CLOSE.charAt(bracket));
            else if (!brackets.isEmpty() && brackets.peek() == ch) brackets.pop();
            if (SEPARATORS.indexOf(ch) >= 0) {
                if (brackets.isEmpty() && !segment.isEmpty()) {
                    keys.add(segment.toString());
                    segment.setLength(0);
                }
            } else if (ch != ' ') {
                whole.append(ch);
                segment.append(ch);
            }
        }
        if (!whole.isEmpty()) keys.add(whole.toString());
        if (!segment.isEmpty()) keys.add(segment.toString());
        return keys;
    }

    public static Option compose(String lemma, List<Sense> ordered) {
        var seen = new HashSet<String>();
        var groups = new ArrayList<Sense>();
        var text = new StringBuilder();
        int length = 0;
        String anchor = "unknown";
        for (var sense : ordered) {
            if (!readable(sense.zh()) || !seen.add(normalized(sense.zh()))) continue;
            int added = length(sense.zh()) + (groups.isEmpty() ? 0 : SEPARATOR.length());
            if (length + added > BUDGET) continue;
            if (!groups.isEmpty()) text.append(SEPARATOR);
            text.append(sense.zh());
            groups.add(sense);
            length += added;
            if ("unknown".equals(anchor)) anchor = sense.pos();
        }
        return groups.isEmpty() ? null : new Option(lemma, groups, anchor, text.toString(), length);
    }

    public static Set<String> keysOf(List<Sense> senses) {
        var keys = new HashSet<String>();
        for (var sense : senses) keys.addAll(keys(sense.zh()));
        return Set.copyOf(keys);
    }
}
