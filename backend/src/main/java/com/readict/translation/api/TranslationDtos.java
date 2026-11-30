package com.readict.translation.api;
import java.util.*;
import java.time.Instant;
import com.readict.lexical.api.DictionaryLookupDtos.SourceContext;
public final class TranslationDtos {
    private TranslationDtos() {}
    public record Segment(String blockId,Integer start,Integer end) {}
    public record PassageSource(UUID artifactId,String spineHref,List<Segment> segments,String text) {}
    public record Request(String kind,UUID bookId,String sourceLang,String targetLang,SourceContext wordSource,PassageSource passageSource) {}
    public record Response(UUID translationId,String sourceText,String text,String provider,String model,String sourceLang,String targetLang,Instant translatedAt,boolean cacheHit) {}
}
