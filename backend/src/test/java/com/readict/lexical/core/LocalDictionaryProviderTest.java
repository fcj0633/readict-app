package com.readict.lexical.core;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.readict.lexical.core.DictionaryJson.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import com.readict.lexical.infrastructure.persistence.mapper.DictionaryMapper;
import com.readict.shared.persistence.typehandler.UuidBinaryTypeHandler;
import org.springframework.dao.DataAccessResourceFailureException;

class LocalDictionaryProviderTest {
 static final class MutableClock extends Clock {long ms;public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return Instant.ofEpochMilli(ms);}}
 DictionaryMapper db;MutableClock clock;LocalDictionaryProvider provider;
 byte[] id=UuidBinaryTypeHandler.encode(UUID.randomUUID());
 Map<String,Object> active(byte[] value,String version){return Map.of("dataset_id",value,"status","READY","manifest",json(Map.ofEntries(Map.entry("datasetId",UuidBinaryTypeHandler.decode(value).toString()),Map.entry("datasetVersion",version),Map.entry("schemaVersion","readict-oald10-bundle-1"),Map.entry("provider","local-oald10"),Map.entry("normalizationVersion","lexical-normalize-v1"),Map.entry("converterVersion","oald10-import-1.0.2"),Map.entry("morphologyVersion","lemminflect-0.2.3-corroborated-v1"),Map.entry("rulesVersion","oald10-structure-v3"),Map.entry("policyVersion","oald10-policy-v1"),Map.entry("quality",Map.of("technicalEligible",true)))));}
 @BeforeEach void init(){db=mock(DictionaryMapper.class);clock=new MutableClock();provider=new LocalDictionaryProvider(db,clock);when(db.active()).thenReturn(active(id,"v1"));when(db.findEntries(any(),any())).thenReturn(List.of());}
 @Test void notFoundCacheExpiresAndActivePointerIsNeverCached(){assertThat(provider.lookup("absent",null).status()).isEqualTo("NOT_FOUND");provider.lookup("absent",null);verify(db,times(2)).active();verify(db,times(1)).findEntries(any(),any());clock.ms=30000;provider.lookup("absent",null);verify(db,times(2)).findEntries(any(),any());}
 @Test void switchingDatasetDoesNotReuseNegativeCache(){provider.lookup("absent",null);when(db.active()).thenReturn(active(UuidBinaryTypeHandler.encode(UUID.randomUUID()),"v2"));provider.lookup("absent",null);verify(db,times(2)).findEntries(any(),any());}
 @Test void faultIsNotNegativeCachedAndMissingDatasetIsNotNotFound(){when(db.active()).thenReturn(Map.of("version",0));assertThatThrownBy(()->provider.lookup("book",null)).hasMessage("DICTIONARY_NOT_CONFIGURED");when(db.active()).thenThrow(new DataAccessResourceFailureException("secret"));assertThatThrownBy(()->provider.lookup("book",null)).hasMessage("DICTIONARY_UNAVAILABLE");assertThat(provider.cachedKeys()).isZero();}
 @Test void invalidQueryDoesNotTouchDatabaseAndCapacityIsBounded(){assertThat(provider.lookup("two words",null).status()).isEqualTo("UNSUPPORTED_QUERY");verifyNoInteractions(db);for(int i=0;i<2005;i++)provider.lookup("word"+i,null);assertThat(provider.cachedKeys()).isEqualTo(2000);assertThat(provider.estimatedCacheBytes()).isLessThanOrEqualTo(16*1024*1024);}
 @Test void ambiguousCandidatesAreRetainedAndPosOnlyReordersSenses(){
  String a=UUID.randomUUID().toString(),b=UUID.randomUUID().toString();when(db.findEntries(any(),any())).thenReturn(List.of(Map.of("id",DictionaryImporter.bytes(a),"metadata","{\"entryId\":\""+a+"\",\"lemmaKey\":\"saw\",\"sourceOrdinal\":0,\"references\":[],\"notes\":[]}"),Map.of("id",DictionaryImporter.bytes(b),"metadata","{\"entryId\":\""+b+"\",\"lemmaKey\":\"see\",\"sourceOrdinal\":1,\"references\":[],\"notes\":[]}")));
  when(db.findSenses(any(),any())).thenReturn(List.of(Map.of("entry_id",DictionaryImporter.bytes(a),"metadata","{\"pos\":\"noun\",\"zh\":\"自建一\",\"providerOrder\":0}"),Map.of("entry_id",DictionaryImporter.bytes(a),"metadata","{\"pos\":\"verb\",\"zh\":\"自建二\",\"providerOrder\":1}"),Map.of("entry_id",DictionaryImporter.bytes(b),"metadata","{\"pos\":\"verb\",\"zh\":\"自建三\",\"providerOrder\":0}")));
  var r=provider.lookup("saw","verb");assertThat(r.status()).isEqualTo("AMBIGUOUS");assertThat(r.resolvedLemmaKey()).isNull();assertThat(r.regions().size()).isEqualTo(2);assertThat(r.regions().get(0).path("senses").get(0).path("pos").asText()).isEqualTo("verb");assertThat(provider.lookup("saw",null).regions().get(0).path("senses").get(0).path("pos").asText()).isEqualTo("noun");
 }
 void successfulFixture(String zh){String entry=UUID.randomUUID().toString();when(db.findEntries(any(),any())).thenReturn(List.of(Map.of("id",DictionaryImporter.bytes(entry),"metadata","{\"entryId\":\""+entry+"\",\"lemmaKey\":\"sample\",\"references\":[],\"notes\":[]}")));var senses=new ArrayList<Map<String,Object>>();for(int i=0;i<5;i++)senses.add(Map.of("entry_id",DictionaryImporter.bytes(entry),"metadata",json(Map.of("pos","noun","zh",zh,"providerOrder",i))));when(db.findSenses(any(),any())).thenReturn(senses);}
 @Test void successfulCacheExpiresAtTenMinutes(){successfulFixture("自建");provider.lookup("sample",null);clock.ms=599999;provider.lookup("sample",null);verify(db,times(1)).findEntries(any(),any());clock.ms=600000;provider.lookup("sample",null);verify(db,times(2)).findEntries(any(),any());}
 @Test void oversizedResultsAreNeverCached(){successfulFixture("字".repeat(10000));provider.lookup("sample",null);provider.lookup("sample",null);assertThat(provider.cachedKeys()).isZero();verify(db,times(2)).findEntries(any(),any());}
 @Test void estimatedByteBudgetEvictsBeforeKeyLimit(){successfulFixture("字".repeat(1000));for(int i=0;i<800;i++)provider.lookup("term"+i,null);assertThat(provider.estimatedCacheBytes()).isLessThanOrEqualTo(16*1024*1024);assertThat(provider.cachedKeys()).isLessThan(800);}

 @Test void navigationIsReferenceOnlyAndNeverRequestedAfterTrustedResults(){
  String entry=UUID.randomUUID().toString();var e=Map.<String,Object>of("id",DictionaryImporter.bytes(entry),"metadata",json(Map.of("entryId",entry,"headword","target","lemmaKey","target")));
  var f=Map.<String,Object>of("metadata",json(Map.of("entryId",entry,"relation","NAVIGATION","priority",30,"identityConfirmed",false,"evidence",List.of(Map.of("kind","SOURCE_NAVIGATION")))));
  when(db.findForms(any(),any(),eq(true))).thenReturn(List.of(f));when(db.entriesByIds(any(),any())).thenReturn(List.of(e));when(db.findSenses(any(),any())).thenReturn(List.of(Map.of("entry_id",DictionaryImporter.bytes(entry),"metadata",json(Map.of("senseId","s1","pos","noun","zh","合成释义","providerOrder",0)))));
  var r=provider.lookup("related",null);assertThat(r.status()).isEqualTo("NOT_FOUND");assertThat(r.resultKind()).isEqualTo("REFERENCE_ONLY");assertThat(r.resolvedLemmaKey()).isNull();assertThat(r.regions().get(0).path("favoritable").asBoolean()).isFalse();
  provider.clearCache();clearInvocations(db);when(db.findEntries(any(),any())).thenReturn(List.of(e));r=provider.lookup("target",null);assertThat(r.status()).isEqualTo("FOUND");verify(db,never()).findForms(any(),any(),eq(true));
 }
 @Test void exactAndInflectionAreCombinedAndStrongestEvidenceWins(){
  String a=UUID.randomUUID().toString(),b=UUID.randomUUID().toString();
  when(db.findEntries(any(),any())).thenReturn(List.of(Map.of("id",DictionaryImporter.bytes(a),"metadata",json(Map.of("entryId",a,"headword","saw","lemmaKey","saw")))));
  var forms=new ArrayList<Map<String,Object>>();for(String entry:List.of(a,b))forms.add(Map.of("metadata",json(Map.of("entryId",entry,"relation","INFLECTION","priority",10,"identityConfirmed",true,"evidence",List.of(Map.of("kind","SOURCE_INFLECTION"))))));when(db.findForms(any(),any(),eq(false))).thenReturn(forms);
  when(db.entriesByIds(any(),any())).thenReturn(List.of(Map.of("id",DictionaryImporter.bytes(b),"metadata",json(Map.of("entryId",b,"headword","see","lemmaKey","see")))));
  var senses=new ArrayList<Map<String,Object>>();for(String entry:List.of(a,b))senses.add(Map.of("entry_id",DictionaryImporter.bytes(entry),"metadata",json(Map.of("pos","verb","zh","合成义项","providerOrder",0))));when(db.findSenses(any(),any())).thenReturn(senses);
  var r=provider.lookup("saw",null);assertThat(r.status()).isEqualTo("AMBIGUOUS");assertThat(r.regions()).hasSize(2);assertThat(r.regions().get(0).path("matchKind").asText()).isEqualTo("EXACT");assertThat(r.regions().get(1).path("lemmaKey").asText()).isEqualTo("see");verify(db,never()).findForms(any(),any(),eq(true));
 }
 @Test void legacyActiveDatasetIsRejectedBeforeUsingCache(){
  provider.lookup("absent",null);when(db.active()).thenReturn(Map.of("dataset_id",id,"status","READY","manifest","{\"schemaVersion\":\"readict-col-bundle-2\"}"));assertThatThrownBy(()->provider.lookup("absent",null)).hasMessage("DATASET_NOT_READY");
 }

}
