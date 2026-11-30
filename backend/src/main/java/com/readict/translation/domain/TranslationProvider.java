package com.readict.translation.domain;

public interface TranslationProvider {
    record Result(String text, String model, Long inputTokens, Long outputTokens) {}
    Result translate(String canonicalText);
}
