package com.readict.translation.domain;

public interface TranslationProvider {
    record Result(String text, String model, Long inputTokens, Long outputTokens) {}
    Result translate(String canonicalText);
    Result explainWord(String sentence, int wordStart, int wordEnd);
}
