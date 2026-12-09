package com.readict.lexical.audio;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import com.readict.lexical.infrastructure.persistence.mapper.AudioMapper;
import com.readict.lexical.core.DictionaryImporter;
import org.springframework.dao.DataAccessResourceFailureException;

class AudioCatalogTest {
    AudioMapper db=mock(AudioMapper.class);
    static class MutableClock extends Clock {long ms;public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return Instant.ofEpochMilli(ms);}}
    MutableClock clock=new MutableClock();AudioCatalog catalog=new AudioCatalog(db,clock);
    Map<String,Object> active(){return Map.of("dataset_id",DictionaryImporter.bytes(UUID.randomUUID().toString()),"status","READY","manifest","{\"version\":\"test\",\"normalizeVersion\":\"col-normalize-v1\"}");}
    Map<String,Object> recording(String accent,int sha){byte[] digest=new byte[32];digest[0]=(byte)sha;return Map.of("id",DictionaryImporter.bytes(UUID.randomUUID().toString()),"output_sha",digest,"accent",accent,"duration_ms",500);}
    @Test void unconfiguredAndDatabaseFailureAreDifferent(){when(db.active()).thenReturn(Map.of());assertThat(catalog.find("sample").status()).isEqualTo("notConfigured");when(db.active()).thenThrow(new DataAccessResourceFailureException("private"));assertThatThrownBy(()->catalog.find("sample")).hasMessage("AUDIO_DATABASE_UNAVAILABLE");}
    @Test void sameHashDeduplicatesButAmbiguousAccentDoesNotHideOtherAccent(){when(db.active()).thenReturn(active());when(db.find(any(),any())).thenReturn(List.of(recording("en-GB",1),recording("en-GB",2),recording("en-US",3),recording("en-US",3)));var r=catalog.find("sample");assertThat(r.status()).isEqualTo("ambiguous");assertThat(r.items()).hasSize(1);assertThat(r.items().getFirst().accent()).isEqualTo("en-US");}
    @Test void activeIsNotCachedAndEntriesExpireAfterFiveMinutes(){when(db.active()).thenReturn(active());when(db.find(any(),any())).thenReturn(List.of(recording("en-GB",1)));catalog.find("sample");catalog.find("Sample");verify(db,times(2)).active();verify(db,times(1)).find(any(),any());clock.ms=300000;catalog.find("sample");verify(db,times(2)).find(any(),any());when(db.active()).thenReturn(active());catalog.find("sample");verify(db,times(3)).find(any(),any());}
    @Test void unsupportedManifestNormalizationNeverQueriesMediaIndex(){when(db.active()).thenReturn(Map.of("dataset_id",DictionaryImporter.bytes(UUID.randomUUID().toString()),"status","READY","manifest","{\"normalizeVersion\":\"future\"}"));assertThatThrownBy(()->catalog.find("sample")).hasMessage("AUDIO_NORMALIZATION_UNSUPPORTED");verify(db,never()).find(any(),any());}
    @Test void cacheEvictsAfterFiveThousandKeysAndFaultsAreNeverCached(){when(db.active()).thenReturn(active());when(db.find(any(),any())).thenReturn(List.of());for(int i=0;i<5001;i++)catalog.find("word"+i);catalog.find("word0");verify(db,times(5002)).find(any(),any());when(db.find(any(),any())).thenThrow(new DataAccessResourceFailureException("private"));assertThatThrownBy(()->catalog.find("fault")).hasMessage("AUDIO_DATABASE_UNAVAILABLE");assertThatThrownBy(()->catalog.find("fault")).hasMessage("AUDIO_DATABASE_UNAVAILABLE");verify(db,times(2)).find(any(),eq("fault"));}
    @Test void unconfiguredSnapshotStaysUnconfiguredAfterActivation() {
        when(db.active()).thenReturn(Map.of());var snapshot=catalog.snapshot();
        when(db.active()).thenReturn(active());
        assertThat(catalog.findInSnapshot("child",snapshot).status()).isEqualTo("notConfigured");
        verify(db,times(1)).active();verify(db,never()).find(any(),any());
    }
    @Test void existingAudioAlgorithmUsesTheSharedNormalizationGolden() throws Exception {
        var fixture=com.readict.lexical.core.DictionaryJson.parse(java.nio.file.Files.readString(java.nio.file.Path.of("../tools/oald10-import/fixtures/golden.json")));
        when(db.active()).thenReturn(active());when(db.find(any(),any())).thenReturn(List.of());
        for(var item:fixture.path("normalization")) {
            String input=null;
            if(!item.path("codePoints").isNull()) {
                StringBuilder builder=new StringBuilder();for(var cp:item.path("codePoints"))builder.appendCodePoint(cp.asInt());input=builder.toString();
            }
            final String word=input;clearInvocations(db);var isolated=new AudioCatalog(db);
            if(item.path("expected").isNull()) {
                assertThatThrownBy(()->isolated.find(word)).isInstanceOf(com.readict.lexical.core.DictionaryJson.DictionaryFailure.class);
                verify(db,never()).find(any(),any());
            } else {
                isolated.find(word);verify(db).find(any(),eq(item.path("expected").asString()));
            }
        }
    }
}
