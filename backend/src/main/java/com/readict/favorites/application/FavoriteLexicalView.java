package com.readict.favorites.application;

import java.util.*;
import org.springframework.stereotype.Component;
import com.readict.favorites.infrastructure.persistence.FavoriteRepository;
import com.readict.lexical.core.DictionaryProvider;
import tools.jackson.databind.JsonNode;

/** Builds the current full dictionary view for a saved favorite without exposing provider metadata. */
@Component
public class FavoriteLexicalView {
    public record View(String ipa,List<Map<String,Object>> groups,String definitionStatus,boolean dictionaryChanged) {}

    private final DictionaryProvider dictionary;
    public FavoriteLexicalView(DictionaryProvider dictionary) { this.dictionary=dictionary; }

    public View view(Map<String,Object> row,int limit) {
        String lemmaKey=text(row,"lemma_key"), lemma=text(row,"lemma");
        String savedDatasetVersion=text(row,"dataset_version"), savedNormalization=text(row,"normalization_version");
        try {
            var result=dictionary.lookup(lemma,null);
            if(!Set.of("FOUND","AMBIGUOUS").contains(result.status()) || result.dataset()==null
                    || !Objects.equals(savedNormalization,result.dataset().normalizationVersion())) return snapshot(row,limit,true);
            var regions=new ArrayList<JsonNode>();
            for(JsonNode region:result.regions()) if(lemmaKey.equals(region.path("lemmaKey").asString()) && region.path("identityConfirmed").asBoolean() && region.path("favoritable").asBoolean() && !"NAVIGATION".equals(region.path("matchKind").asString())) regions.add(region);
            if(regions.isEmpty()) return snapshot(row,limit,true);
            boolean sameDataset=Objects.equals(savedDatasetVersion,result.dataset().datasetVersion());
            var selected=regions;
            var groups=new ArrayList<Map<String,Object>>();
            var seen=new HashSet<String>();
            for(JsonNode region:selected) {
                var senses=new ArrayList<JsonNode>();
                region.path("senses").forEach(senses::add);
                for(JsonNode sense:senses) {
                    String id=sense.path("senseId").asString();
                    if(id.isBlank() || sense.path("zh").asString().isBlank() || !seen.add(id)) continue;
                    if(groups.size()>=limit) break;
                    groups.add(map("senseId",id,"pos",sense.path("pos").asString("unknown"),
                            "rawPos",sense.path("rawPos").isString()&&!sense.path("rawPos").asString().isBlank()?sense.path("rawPos").asString():null,
                            "zh",sense.path("zh").asString()));
                }
                if(groups.size()>=limit) break;
            }
            if(groups.isEmpty()) return snapshot(row,limit,true);
            String ipa=com.readict.lexical.core.PhoneticSelection.ipa(selected.getFirst());
            return new View(ipa,List.copyOf(groups),"complete",!sameDataset);
        } catch(RuntimeException error) {
            return snapshot(row,limit,true);
        }
    }

    private static View snapshot(Map<String,Object> row,int limit,boolean changed) {
        String meaning=text(row,"meaning_snapshot");
        var group=map("senseId","snapshot:"+FavoriteRepository.id(row,"id"),"pos",text(row,"pos_snapshot"),"rawPos",null,"zh",meaning);
        List<Map<String,Object>> groups=limit>0?List.of(group):List.of();
        return new View(text(row,"ipa_snapshot"),groups,"snapshot",changed);
    }

    private static String text(Map<String,Object> row,String key) { return FavoriteRepository.text(row,key); }
    private static Map<String,Object> map(Object... pairs) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2) result.put((String)pairs[i],pairs[i+1]);
        return result;
    }
}
