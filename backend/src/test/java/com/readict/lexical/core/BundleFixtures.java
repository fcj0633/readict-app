package com.readict.lexical.core;
import static com.readict.lexical.core.DictionaryJson.*;
import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.node.*;

/** Self-authored OALD10 records. No proprietary source content. */
public final class BundleFixtures {
    private BundleFixtures(){}
    public static Path create(Path root,int size)throws Exception {
        Files.createDirectories(root);Path original=Path.of("../tools/oald10-import/fixtures/synthetic-bundle");
        var m=(ObjectNode)parse(Files.readString(original.resolve("manifest.json")));String version="it_"+UUID.randomUUID();m.put("datasetVersion",version);
        String hash=hash(List.of(m.path("schemaVersion").asText(),m.path("source").path("sourceHash").asText(),version,m.path("converterVersion").asText(),m.path("normalizationVersion").asText(),m.path("morphologyVersion").asText(),m.path("rulesVersion").asText()));String dataset=uuid(hash).toString();m.put("identityHash",hash);m.put("datasetId",dataset);
        var originalEntry=(ObjectNode)parse(Files.readAllLines(original.resolve("entries.jsonl")).getFirst());var originalSense=(ObjectNode)parse(Files.readAllLines(original.resolve("senses.jsonl")).getFirst());StringBuilder entries=new StringBuilder(),senses=new StringBuilder();String first=null;
        for(int i=0;i<size;i++){
            var e=originalEntry.deepCopy();var loc=(ObjectNode)e.path("sourceLocator");loc.put("ownerPath","/definitions/"+i);String id=identity(BundleValidator.entryTuple(dataset,loc)).toString();if(first==null)first=id;e.put("entryId",id);e.put("entryKey","s0:o"+i);e.put("headword","testword");e.put("lemmaKey","testword");e.put("sectionOrder",i);entries.append(json(e)).append('\n');
            var sense=originalSense.deepCopy();String path="/definitions/"+i+"/content";((ObjectNode)sense.path("sourceLocator")).put("sensePath",path);sense.put("entryId",id);sense.put("senseId",identity(BundleValidator.senseTuple(id,path)).toString());senses.append(json(sense)).append('\n');
        }
        Files.writeString(root.resolve("entries.jsonl"),entries);Files.writeString(root.resolve("senses.jsonl"),senses);
        var form=JSON.createObjectNode();form.put("surfaceKey","alias");form.put("entryId",first);form.put("relation","INFLECTION");form.put("priority",10);form.put("identityConfirmed",true);var ev=form.putArray("evidence").addObject();ev.put("kind","SOURCE_FORM_NOTICE");ev.put("pos","verb");var loc=originalEntry.path("sourceLocator").deepCopy();((ObjectNode)loc).put("nodePath","/definitions/0/content");ev.set("sourceLocator",loc);Files.writeString(root.resolve("forms.jsonl"),json(form)+"\n");
        var counts=(ObjectNode)m.path("counts");counts.put("entries",size);counts.put("senses",size);counts.put("forms",1);counts.put("rowsWithEntry",1);
        var q=(ObjectNode)parse(Files.readString(original.resolve("quality-report.json")));q.set("counts",counts.deepCopy());q.putObject("relations").put("INFLECTION",1);Files.writeString(root.resolve("quality-report.json"),json(q)+"\n");Files.writeString(root.resolve("manifest.json"),json(m)+"\n");rehash(root);return root.toRealPath();
    }
    public static void rehash(Path root)throws Exception{
        var m=(ObjectNode)parse(Files.readString(root.resolve("manifest.json")));var files=m.putArray("files");List<Object> tuples=new ArrayList<>();
        for(String name:BundleValidator.FILES){byte[] bytes=Files.readAllBytes(root.resolve(name));var f=files.addObject();f.put("name",name);f.put("sizeBytes",bytes.length);String sha=digest(bytes);f.put("sha256",sha);tuples.add(List.of(name,bytes.length,sha));}
        m.put("contentHash",hash(tuples));Files.writeString(root.resolve("manifest.json"),json(m)+"\n");
    }
}
