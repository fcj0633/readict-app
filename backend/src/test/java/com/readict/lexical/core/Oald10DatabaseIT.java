package com.readict.lexical.core;

import static com.readict.lexical.core.DictionaryJson.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.readict.lexical.tool.DictionaryToolConfiguration;
import com.readict.lexical.infrastructure.persistence.mapper.DictionaryMapper;
import com.readict.shared.persistence.typehandler.UuidBinaryTypeHandler;
import com.readict.support.TestDatabaseInitializer;
import tools.jackson.databind.JsonNode;

/** Explicit private full-package test. Leaves READY data; restores only its own active pointer via CAS. */
@SpringBootTest(classes=DictionaryToolConfiguration.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
@ContextConfiguration(initializers=TestDatabaseInitializer.class)
@EnabledIfSystemProperty(named="oald10.bundle",matches=".+")
class Oald10DatabaseIT {
    @Autowired DictionaryMapper db;
    @Autowired DictionaryImporter importer;
    @Autowired LocalDictionaryProvider provider;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager tm;
    private final Map<String,Object> report=new LinkedHashMap<>();
    private final Map<String,JsonNode> entries=new HashMap<>();
    private final Map<String,List<String>> heads=new HashMap<>(),senseIds=new HashMap<>();
    private final Map<String,Map<String,Integer>> trusted=new HashMap<>(),navigation=new HashMap<>();
    private final Map<String,Object> comparison=new LinkedHashMap<>();
    private static String uuid(byte[] id){return UuidBinaryTypeHandler.decode(id).toString();}
    private static JsonNode canonical(JsonNode n){if(n.isObject()){var result=JSON.createObjectNode();List<String> keys=new ArrayList<>();n.propertyNames().forEach(keys::add);Collections.sort(keys);for(String k:keys)result.set(k,canonical(n.path(k)));return result;}if(n.isArray()){var result=JSON.createArrayNode();for(var item:n)result.add(canonical(item));return result;}return n;}
    private static String key(JsonNode n,int table){return table==0?n.path("entryId").asText():table==1?n.path("senseId").asText():json(List.of(n.path("surfaceKey").asText(),n.path("entryId").asText(),n.path("relation").asText()));}
    @Test void fullImportContentQueriesAndPerformance()throws Exception{
        String schema=jdbc.queryForObject("SELECT DATABASE()",String.class);assertEquals("readict_test",schema);assertTrue(jdbc.queryForObject("SELECT CURRENT_USER()",String.class).startsWith("readict_test_app@"));
        report.put("database",schema);report.put("mysqlVersion",jdbc.queryForObject("SELECT VERSION()",String.class));report.put("javaVersion",System.getProperty("java.version"));
        var before=db.active();byte[] original=(byte[])before.get("dataset_id");long ownedVersion=-1;byte[] id=null;
        report.put("activeBefore",Map.of("datasetId",original==null?"NULL":uuid(original),"version",DictionaryImporter.number(before,"version")));
        try(var frozen=new BundleValidator().freeze(Path.of(System.getProperty("oald10.bundle")))){
            var bundle=frozen.bundle();var manifest=bundle.manifest();id=DictionaryImporter.bytes(manifest.path("datasetId").asText());report.put("datasetId",manifest.path("datasetId").asText());report.put("contentHash",manifest.path("contentHash").asText());
            long start=System.nanoTime();var imported=importer.importBundle(bundle,true);report.put("importSeconds",(System.nanoTime()-start)/1e9);assertEquals("READY",imported.get("status"));report.put("import",imported);
            start=System.nanoTime();assertEquals(imported.get("entryCount"),importer.importBundle(bundle,false).get("entryCount"));report.put("repeatImportSeconds",(System.nanoTime()-start)/1e9);
            assertArrayEquals(original,(byte[])db.active().get("dataset_id"));
            report.put("databaseConsistency",verifyDatabase(bundle.root(),id));
            assertEquals(manifest,parse((String)db.dataset(id).get("manifest")));
            index(bundle.root());
            ownedVersion=((Number)importer.activate(manifest.path("datasetId").asText(),DictionaryImporter.number(before,"version")).get("activeVersion")).longValue();
            List<String> examples=List.of("obscure","reluctant","apprehension","wistful","written","went","children","people","oxen","saw","left","lying","lie","verandah","okay","an","can't","zzzznonexistentword","men","geese","knives");
            List<Object> examplesReport=new ArrayList<>();for(String word:examples){checkQuery(word);var r=provider.lookup(word,null);examplesReport.add(Map.of("query",word,"status",r.status(),"resultKind",r.resultKind(),"resolvedLemmaKey",r.resolvedLemmaKey()==null?"NULL":r.resolvedLemmaKey(),"entries",ids(r),"lemmas",lemmas(r)));}comparison.put("examples",examplesReport);
            String corpus=System.getProperty("oald10.corpus");assertNotNull(corpus,"Pass the frozen R03-01 corpus-results.json");var rows=parse(Files.readString(Path.of(corpus)));assertEquals(8485,rows.size());long occurrences=0;for(var row:rows){checkQuery(row.path("query").asText());occurrences+=row.path("occurrences").asLong();}assertEquals(111648,occurrences);comparison.put("corpus",Map.of("types",rows.size(),"occurrences",occurrences,"inputSha256",BundleValidator.fileHash(Path.of(corpus)),"trustedDifferences",0,"senseDifferences",0));
            Path reference=Path.of(System.getProperty("oald10.samples","../tools/oald10-import/fixtures/quality-freeze.json"));var samples=parse(Files.readString(reference));assertEquals(300,samples.path("morphology").size());int successes=0;
            for(var sample:samples.path("morphology")){String word=sample.path("surface").asText();checkQuery(word);var result=provider.lookup(word,null);boolean valid=false;for(var region:result.regions())if(region.path("identityConfirmed").asBoolean())for(var lemma:sample.path("acceptableLemmas"))if(lemma.asText().equals(region.path("lemmaKey").asText()))for(var sense:region.path("senses"))if(sense.path("pos").asText().equals(sample.path("pos").asText()))valid=true;if(valid)successes++;}
            comparison.put("developmentMorphology",Map.of("samples",300,"correctLemmaPos",successes,"inputSha256",BundleValidator.fileHash(reference),"independentHoldout",false));assertEquals(300,successes);
            report.put("queryComparison",comparison);report.put("performance",performance());report.put("status","PASS");
        }finally{
            if(ownedVersion>=0){byte[] ownedId=id;long version=ownedVersion;new TransactionTemplate(tm).executeWithoutResult(tx->{var active=db.lockActive();assertEquals(version,DictionaryImporter.number(active,"version"),"External active-pointer change: do not restore");assertArrayEquals(ownedId,(byte[])active.get("dataset_id"));assertEquals(1,db.activate(original,version));});}
            var after=db.active();report.put("activeAfter",Map.of("datasetId",after.get("dataset_id")==null?"NULL":uuid((byte[])after.get("dataset_id")),"version",DictionaryImporter.number(after,"version")));assertArrayEquals(original,(byte[])after.get("dataset_id"));
            String output=System.getProperty("oald10.database.report");if(output!=null)Files.writeString(Path.of(output),json(report)+"\n");
        }
    }
    private Map<String,Object> verifyDatabase(Path root,byte[] dataset)throws Exception{
        var results=new LinkedHashMap<String,Object>();String[] tables={"dictionary_entry","dictionary_sense","dictionary_form_mapping"};
        for(int table=0;table<3;table++){
            final int t=table;Map<String,String> expected=new HashMap<>();BundleValidator.rows(root.resolve(BundleValidator.FILES.get(t)),n->expected.put(key(n,t),hash(canonical(n))));long count=expected.size();AtomicLong checked=new AtomicLong();
            jdbc.query("SELECT *,CAST(metadata_json AS CHAR CHARACTER SET utf8mb4) AS metadata FROM "+tables[t]+" WHERE dataset_id=?",(org.springframework.jdbc.core.RowCallbackHandler)rs->{
                var n=parse(rs.getString("metadata"));String record=key(n,t);assertEquals(expected.remove(record),hash(canonical(n)),"DB metadata differs at "+tables[t]+":"+record);
                assertArrayEquals(dataset,rs.getBytes("dataset_id"));
                if(t==0){assertEquals(n.path("entryId").asText(),uuid(rs.getBytes("id")));for(String field:List.of("headword","entryKey","lemmaKey"))assertEquals(n.path(field).asText(),rs.getString(snake(field)));for(String field:List.of("sourceOrdinal","sectionOrder","componentOrder"))assertEquals(n.path(field).asLong(),rs.getLong(snake(field)));}
                else if(t==1){assertEquals(n.path("senseId").asText(),uuid(rs.getBytes("id")));assertEquals(n.path("entryId").asText(),uuid(rs.getBytes("entry_id")));assertEquals(n.path("providerOrder").asInt(),rs.getInt("provider_order"));assertEquals(n.path("pos").asText(),rs.getString("pos"));assertEquals(n.path("zh").asText(),rs.getString("zh"));}
                else{assertEquals(n.path("entryId").asText(),uuid(rs.getBytes("entry_id")));assertEquals(n.path("surfaceKey").asText(),rs.getString("surface_key"));assertEquals(n.path("relation").asText(),rs.getString("relation"));assertEquals(n.path("priority").asInt(),rs.getInt("priority"));assertEquals(n.path("identityConfirmed").asBoolean(),rs.getBoolean("identity_confirmed"));}
                checked.incrementAndGet();
            },dataset);
            assertTrue(expected.isEmpty(),"Missing DB rows");assertEquals(count,checked.get());results.put(tables[t],Map.of("records",count,"metadataAndColumnsCompared",checked.get(),"differences",0));
        }
        assertEquals(0,db.emptyEntries(dataset));results.put("status","PASS");return results;
    }
    private static String snake(String value){return value.replaceAll("([A-Z])","_$1").toLowerCase(Locale.ROOT);}
    private void index(Path root){
        BundleValidator.rows(root.resolve("entries.jsonl"),e->{String id=e.path("entryId").asText();entries.put(id,e);heads.computeIfAbsent(e.path("lemmaKey").asText(),k->new ArrayList<>()).add(id);});
        BundleValidator.rows(root.resolve("senses.jsonl"),s->senseIds.computeIfAbsent(s.path("entryId").asText(),k->new ArrayList<>()).add(s.path("senseId").asText()));
        BundleValidator.rows(root.resolve("forms.jsonl"),f->{var map=f.path("identityConfirmed").asBoolean()?trusted:navigation;map.computeIfAbsent(f.path("surfaceKey").asText(),k->new HashMap<>()).merge(f.path("entryId").asText(),f.path("priority").asInt(),Math::min);});
    }
    private List<String> ids(DictionaryProvider.LookupResult r){List<String> result=new ArrayList<>();for(var e:r.regions())result.add(e.path("entryId").asText());return result;}
    private List<String> lemmas(DictionaryProvider.LookupResult r){List<String> result=new ArrayList<>();for(var e:r.regions())result.add(e.path("lemmaKey").asText());return result.stream().distinct().toList();}
    private void checkQuery(String word){
        String key;try{key=normalize(word);}catch(DictionaryFailure e){assertEquals("UNSUPPORTED_QUERY",provider.lookup(word,null).status());return;}
        Map<String,Integer> expected=new HashMap<>();for(String id:heads.getOrDefault(key,List.of()))expected.put(id,0);trusted.getOrDefault(key,Map.of()).forEach((id,priority)->expected.merge(id,priority,Math::min));boolean reference=expected.isEmpty();if(reference)expected.putAll(navigation.getOrDefault(key,Map.of()));
        List<String> ordered=new ArrayList<>(expected.keySet());ordered.sort(Comparator.comparingInt((String id)->expected.get(id)).thenComparingLong(id->entries.get(id).path("sourceOrdinal").asLong()).thenComparingLong(id->entries.get(id).path("sectionOrder").asLong()).thenComparing(id->id));
        var r=provider.lookup(word,null);assertEquals(ordered,ids(r),"Candidate/order difference: "+word);assertEquals(reference?expected.isEmpty()?"NONE":"REFERENCE_ONLY":"TRUSTED",r.resultKind());
        Set<String> lemmas=new HashSet<>();for(int i=0;i<r.regions().size();i++){var region=r.regions().get(i);String id=region.path("entryId").asText();assertEquals(i,region.path("regionOrder").asInt());assertEquals(!reference,region.path("favoritable").asBoolean());assertEquals(!reference,region.path("identityConfirmed").asBoolean());List<String> actual=new ArrayList<>();for(var sense:region.path("senses"))actual.add(sense.path("senseId").asText());assertEquals(senseIds.get(id),actual,"Sense loss: "+word);if(!reference)lemmas.add(region.path("lemmaKey").asText());}
        assertEquals(reference?"NOT_FOUND":lemmas.size()==1?"FOUND":"AMBIGUOUS",r.status());assertEquals(lemmas.size()==1?lemmas.iterator().next():null,r.resolvedLemmaKey());
    }
    private Object performance(){
        AtomicLong calls=new AtomicLong();
        DictionaryMapper counted=(DictionaryMapper)java.lang.reflect.Proxy.newProxyInstance(DictionaryMapper.class.getClassLoader(),new Class<?>[]{DictionaryMapper.class},(proxy,method,args)->{calls.incrementAndGet();try{return method.invoke(db,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}});
        var measured=new LocalDictionaryProvider(counted);
        Map<String,List<String>> cases=new LinkedHashMap<>();cases.put("exact",List.of("obscure","reluctant","apprehension","wistful"));cases.put("inflection",List.of("written","went","children","oxen"));cases.put("multiple",List.of("saw","left","lying","lie"));cases.put("navigation",List.of("verandah"));cases.put("missing",List.of("an","zzzznonexistentword"));
        Map<String,Object> result=new LinkedHashMap<>();for(var group:cases.entrySet()){
            List<Long> cold=new ArrayList<>(),warm=new ArrayList<>();List<Integer> counts=new ArrayList<>();List<Long> coldCalls=new ArrayList<>(),warmCalls=new ArrayList<>();
            for(int round=0;round<5;round++)for(String word:group.getValue()){measured.clearCache();calls.set(0);long start=System.nanoTime();var r=measured.lookup(word,null);cold.add(System.nanoTime()-start);counts.add(r.regions().size());coldCalls.add(calls.get());}
            for(String word:group.getValue())measured.lookup(word,null);
            for(int round=0;round<5;round++)for(String word:group.getValue()){calls.set(0);long start=System.nanoTime();measured.lookup(word,null);warm.add(System.nanoTime()-start);warmCalls.add(calls.get());}
            result.put(group.getKey(),Map.of("queries",group.getValue(),"rounds",5,"applicationCold",percentiles(cold),"applicationWarm",percentiles(warm),"candidateCounts",counts,"coldMapperCalls",coldCalls,"warmMapperCalls",warmCalls));
        }return Map.of("groups",result,"databaseBufferPool","Not flushed; application cold is not database cold","source","Real MySQL and production Java Provider");
    }
    private Object percentiles(List<Long> values){Collections.sort(values);return Map.of("samples",values.size(),"p50Ms",values.get((int)Math.ceil(values.size()*.50)-1)/1e6,"p95Ms",values.get((int)Math.ceil(values.size()*.95)-1)/1e6);}
}
