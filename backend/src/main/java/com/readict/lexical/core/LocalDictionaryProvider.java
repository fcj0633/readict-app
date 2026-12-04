package com.readict.lexical.core;

import static com.readict.lexical.core.DictionaryJson.*;
import java.time.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.readict.lexical.infrastructure.persistence.mapper.DictionaryMapper;
import com.readict.shared.persistence.typehandler.UuidBinaryTypeHandler;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.*;

/** One OALD10 dataset snapshot per lookup. Array order is the display contract. */
@Service
public class LocalDictionaryProvider implements DictionaryProvider {
    private final DictionaryMapper db;
    private final Clock clock;
    private record Cached(LookupResult result,long until,int bytes) {}
    private record Match(String kind,int priority,boolean identity,JsonNode evidence) {}
    private final LinkedHashMap<String,Cached> cache=new LinkedHashMap<>(32,.75f,true);
    private long cacheBytes;
    @org.springframework.beans.factory.annotation.Autowired
    public LocalDictionaryProvider(DictionaryMapper db){this(db,Clock.systemUTC());}
    LocalDictionaryProvider(DictionaryMapper db,Clock clock){this.db=db;this.clock=clock;}
    @Override public LookupResult lookup(String query,String hint) {
        String key;try{key=normalize(query);}catch(DictionaryFailure e){return new LookupResult("UNSUPPORTED_QUERY",null,null,null,JSON.createArrayNode());}
        check(hint==null||BundleValidator.POS.contains(hint),"POS_HINT_INVALID");
        try {
            var active=db.active();check(active!=null&&active.get("dataset_id")!=null,"DICTIONARY_NOT_CONFIGURED");check("READY".equals(active.get("status")),"DATASET_NOT_READY");
            byte[] id=(byte[])active.get("dataset_id");var m=parse((String)active.get("manifest"));
            check(BundleValidator.supported(m),"DATASET_NOT_READY");
            var ref=new DatasetRef(UuidBinaryTypeHandler.decode(id).toString(),m.path("datasetVersion").asText(),m.path("normalizationVersion").asText(),m.path("provider").asText(),m.path("policyVersion").asText());
            check(ref.datasetId().equals(m.path("datasetId").asText()),"DATASET_NOT_READY");
            String ck=ref.datasetId()+":"+key;LookupResult result=get(ck);if(result==null){result=load(key,id,ref);put(ck,result);}return copy(result,hint,query);
        }catch(DataAccessException e){throw new DictionaryFailure("DICTIONARY_UNAVAILABLE");}
    }
    private LookupResult load(String key,byte[] dataset,DatasetRef ref){
        Map<String,JsonNode> entries=new LinkedHashMap<>();Map<String,Match> matches=new HashMap<>();
        for(var row:db.findEntries(dataset,key)){var e=parse((String)row.get("metadata"));String id=e.path("entryId").asText();entries.put(id,e);matches.put(id,new Match("EXACT",0,true,JSON.createArrayNode()));}
        addForms(key,dataset,false,entries,matches);
        if(entries.isEmpty())addForms(key,dataset,true,entries,matches);
        var regions=JSON.createArrayNode();if(entries.isEmpty())return new LookupResult("NOT_FOUND",key,ref,null,regions);
        var senses=new HashMap<String,List<JsonNode>>();var ids=entries.keySet().stream().map(DictionaryImporter::bytes).toList();
        for(int offset=0;offset<ids.size();offset+=500)for(var row:db.findSenses(dataset,ids.subList(offset,Math.min(offset+500,ids.size())))){
            String id=UuidBinaryTypeHandler.decode((byte[])row.get("entry_id")).toString();senses.computeIfAbsent(id,x->new ArrayList<>()).add(parse((String)row.get("metadata")));
        }
        Set<String> lemmas=new LinkedHashSet<>();
        for(var e:entries.values()){
            String id=e.path("entryId").asText();var definitions=senses.getOrDefault(id,List.of());check(!definitions.isEmpty(),"DATASET_NOT_READY");Match match=matches.get(id);
            if(match.identity())lemmas.add(e.path("lemmaKey").asText());
            ObjectNode region=(ObjectNode)e.deepCopy();region.put("datasetId",ref.datasetId());region.put("datasetVersion",ref.datasetVersion());region.put("normalizationVersion",ref.normalizationVersion());region.put("provider",ref.provider());region.put("providerVersion",ref.datasetVersion());region.put("lemma",e.path("headword").asText());region.put("policyVersion",ref.policyVersion());
            region.put("matchKind",match.kind());region.put("priority",match.priority());region.put("identityConfirmed",match.identity());region.put("favoritable",match.identity());region.set("matchEvidence",match.evidence().deepCopy());
            var defs=region.putArray("senses");definitions.stream().sorted(Comparator.comparingLong(n->n.path("providerOrder").asLong())).forEach(n->defs.add(n.deepCopy()));regions.add(region);
        }
        return new LookupResult(lemmas.isEmpty()?"NOT_FOUND":lemmas.size()>1?"AMBIGUOUS":"FOUND",key,ref,lemmas.size()==1?lemmas.iterator().next():null,regions);
    }
    private void addForms(String key,byte[] dataset,boolean navigation,Map<String,JsonNode> entries,Map<String,Match> matches){
        Set<String> missing=new LinkedHashSet<>();
        for(var row:db.findForms(dataset,key,navigation)){
            var form=parse((String)row.get("metadata"));String id=form.path("entryId").asText(),kind=form.path("relation").asText();boolean identity=form.path("identityConfirmed").asBoolean();int priority=form.path("priority").asInt();
            check(navigation?kind.equals("NAVIGATION")&&!identity&&priority==30:kind.equals("INFLECTION")&&identity&&(priority==10||priority==20),"DATASET_NOT_READY");
            Match previous=matches.get(id);if(previous==null||priority<previous.priority())matches.put(id,new Match(kind,priority,identity,form.path("evidence")));
            if(!entries.containsKey(id))missing.add(id);
        }
        var ids=missing.stream().map(DictionaryImporter::bytes).toList();
        for(int offset=0;offset<ids.size();offset+=500)for(var row:db.entriesByIds(dataset,ids.subList(offset,Math.min(offset+500,ids.size())))){var e=parse((String)row.get("metadata"));entries.put(e.path("entryId").asText(),e);}
        check(missing.stream().allMatch(entries::containsKey),"DATASET_NOT_READY");
    }
    private synchronized LookupResult get(String key){var c=cache.get(key);if(c==null)return null;if(clock.millis()>=c.until){cache.remove(key);cacheBytes-=c.bytes;return null;}return c.result;}
    private synchronized void put(String key,LookupResult result){int size=json(result).getBytes(StandardCharsets.UTF_8).length*2+key.getBytes(StandardCharsets.UTF_8).length*2+256;if(size>256*1024)return;long ttl=result.status().equals("NOT_FOUND")?30000:600000;Cached old=cache.put(key,new Cached(result,clock.millis()+ttl,size));if(old!=null)cacheBytes-=old.bytes;cacheBytes+=size;while(cache.size()>2000||cacheBytes>16L*1024*1024){var i=cache.entrySet().iterator();var c=i.next();cacheBytes-=c.getValue().bytes;i.remove();}}

    private LookupResult copy(LookupResult r,String hint,String original){
        List<JsonNode> regions=new ArrayList<>();
        for(var node:r.regions()){
            var region=(ObjectNode)node.deepCopy();region.put("originalSurface",original);region.put("detectedPos",hint==null?"unknown":hint);region.put("posMethod",hint==null?"UNKNOWN":"CALLER_HINT");
            if(hint!=null){List<JsonNode> senses=new ArrayList<>();region.path("senses").forEach(senses::add);senses.sort(Comparator.comparing(n->!n.path("pos").asText().equals(hint)));var defs=region.putArray("senses");senses.forEach(defs::add);}regions.add(region);
        }
        regions.sort(Comparator.comparingInt((JsonNode n)->n.path("priority").asInt())
            .thenComparing(n->hint!=null&&!hasPos(n,hint))
            .thenComparingLong(n->n.path("sourceOrdinal").asLong())
            .thenComparingLong(n->n.path("sectionOrder").asLong())
            .thenComparingLong(n->n.path("componentOrder").asLong())
            .thenComparing(n->n.path("entryId").asText()));
        var result=JSON.createArrayNode();for(var n:regions){((ObjectNode)n).put("regionOrder",result.size());result.add(n);}
        return new LookupResult(r.status(),r.queryKey(),r.dataset(),r.resolvedLemmaKey(),result);
    }
    private static boolean hasPos(JsonNode region,String pos){for(var s:region.path("senses"))if(s.path("pos").asText().equals(pos))return true;return false;}
    synchronized void clearCache(){cache.clear();cacheBytes=0;}
    synchronized int cachedKeys(){return cache.size();}
    synchronized long estimatedCacheBytes(){return cacheBytes;}
}
