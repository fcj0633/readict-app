package com.readict.lexical.audio;

import static com.readict.lexical.core.DictionaryJson.*;
import static com.readict.lexical.core.DictionaryImporter.*;
import java.time.*;
import java.util.*;
import com.readict.lexical.infrastructure.persistence.mapper.AudioMapper;
import com.readict.shared.persistence.typehandler.UuidBinaryTypeHandler;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataAccessException;

@Service
public class AudioCatalog {
    public record Item(String audioId,String accent,String mime,long durationMs) {}
    public record Pronunciations(String status,String word,String source,String audioDatasetId,String audioDatasetVersion,List<Item> items) {}
    private record Cached(Pronunciations value,long expires) {}
    private final AudioMapper db;
    private final Clock clock;
    private final LinkedHashMap<String,Cached> cache=new LinkedHashMap<>(32,.75f,true);
    @org.springframework.beans.factory.annotation.Autowired
    public AudioCatalog(AudioMapper db){this(db,Clock.systemUTC());}
    AudioCatalog(AudioMapper db,Clock clock){this.db=db;this.clock=clock;}
    /** Captures even an unconfigured catalog, so one response never mixes datasets. */
    public record Snapshot(String datasetId, String version, String normalizeVersion) {}
    public Snapshot snapshot() {
        try {
            var active=db.active();
            if(active==null || active.get("dataset_id")==null) return new Snapshot(null,null,null);
            check("READY".equals(active.get("status")),"AUDIO_NOT_READY");
            var manifest=parse((String)active.get("manifest"));
            String normalization=manifest.path("normalizeVersion").asString();
            check("col-normalize-v1".equals(normalization),"AUDIO_NORMALIZATION_UNSUPPORTED");
            return new Snapshot(UuidBinaryTypeHandler.decode((byte[])active.get("dataset_id")).toString(),manifest.path("version").asString(),normalization);
        } catch(DataAccessException e) { throw new DictionaryFailure("AUDIO_DATABASE_UNAVAILABLE"); }
    }
    public Pronunciations find(String headword) { return findInSnapshot(headword,snapshot()); }
    public Pronunciations findInSnapshot(String headword,Snapshot snapshot) {
        if(snapshot.datasetId()==null) return new Pronunciations("notConfigured",headword,"local-sound",null,null,List.of());
        check("col-normalize-v1".equals(snapshot.normalizeVersion()),"AUDIO_NORMALIZATION_UNSUPPORTED");
        try { return load(headword,normalize(headword),snapshot.datasetId(),snapshot.version()); }
        catch(DataAccessException e) { throw new DictionaryFailure("AUDIO_DATABASE_UNAVAILABLE"); }
    }

    private Pronunciations load(String displayHeadword,String word,String dataset,String datasetVersion) {
        String key=dataset+":"+word;
        Pronunciations result=get(key);
        if(result==null){
            var grouped=new TreeMap<String,LinkedHashMap<String,Item>>();
            for(var row:db.find(bytes(dataset),word)){
                String accent=(String)row.get("accent"),sha=HexFormat.of().formatHex((byte[])row.get("output_sha"));
                grouped.computeIfAbsent(accent,x->new LinkedHashMap<>()).putIfAbsent(sha,new Item(UuidBinaryTypeHandler.decode((byte[])row.get("id")).toString(),accent,"audio/mpeg",number(row,"duration_ms")));
            }
            boolean ambiguous=false;var items=new ArrayList<Item>();for(var group:grouped.values()){if(group.size()==1)items.add(group.values().iterator().next());else ambiguous=true;}
            result=new Pronunciations(ambiguous?"ambiguous":items.isEmpty()?"missing":"available",displayHeadword,"local-sound",dataset,datasetVersion,List.copyOf(items));put(key,result);
        }
        return new Pronunciations(result.status(),displayHeadword,result.source(),result.audioDatasetId(),result.audioDatasetVersion(),result.items());
    }
    private synchronized Pronunciations get(String key){var c=cache.get(key);if(c==null)return null;if(clock.millis()>=c.expires()){cache.remove(key);return null;}return c.value();}
    private synchronized void put(String key,Pronunciations value){cache.put(key,new Cached(value,clock.millis()+300000));while(cache.size()>5000)cache.remove(cache.keySet().iterator().next());}
}
