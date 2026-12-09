package com.readict.lexical.core;
import static com.readict.lexical.core.DictionaryJson.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

class ProductionBundleContractTest {
    @TempDir Path temp;
    @Test void packagedResourcesMatchBuildContracts()throws Exception{
        for(String name:List.of("schema.json","resource-lock.json"))try(var stream=BundleValidator.class.getResourceAsStream("/lexical/oald10/"+name)){assertNotNull(stream);assertArrayEquals(Files.readAllBytes(Path.of("../tools/oald10-import",name)),stream.readAllBytes());}
    }
    @Test void fullProductionValidationWhenRequested()throws Exception{
        String path=System.getProperty("oald10.bundle");Assumptions.assumeTrue(path!=null);
        long start=System.nanoTime();try(var frozen=new BundleValidator().freeze(Path.of(path))){
            var m=frozen.bundle().manifest();assertEquals("local-oald10",m.path("provider").asText());
            String report=System.getProperty("oald10.production.report");if(report!=null)Files.writeString(Path.of(report),json(Map.of("status","PASS","datasetId",m.path("datasetId").asText(),"contentHash",m.path("contentHash").asText(),"counts",m.path("counts"),"seconds",(System.nanoTime()-start)/1e9,"javaVersion",System.getProperty("java.version")))+"\n");
        }
    }
    @Test void typedFieldsOwnersEvidenceAndRelationsRejectResealedBadData()throws Exception{
        for(String kind:List.of("orphanSense","orphanForm","identity","priority","owner","evidenceRow","evidenceOwnerType","sourceConflict","pos","textType","numberOverflow","locatorTraversal","redirect")){
            Path root=BundleFixtures.create(temp.resolve(kind),1);String file=Set.of("orphanSense","owner","textType").contains(kind)?"senses.jsonl":kind.equals("numberOverflow")||kind.equals("locatorTraversal")?"entries.jsonl":"forms.jsonl";
            var n=(ObjectNode)parse(Files.readString(root.resolve(file)));
            switch(kind){
                case "orphanSense","orphanForm"->n.put("entryId",UUID.randomUUID().toString());
                case "identity"->n.put("identityConfirmed",false);
                case "priority"->n.put("priority",20);
                case "owner"->((ObjectNode)n.path("sourceLocator")).put("sensePath","/definitions/99/content");
                case "evidenceRow"->((ObjectNode)n.path("evidence").get(0).path("sourceLocator")).put("row",999);
                case "evidenceOwnerType"->((ObjectNode)n.path("evidence").get(0).path("sourceLocator")).put("ownerPath",42);
                case "sourceConflict"->((ObjectNode)n.path("evidence").get(0).path("sourceLocator")).put("recordHash","0".repeat(64));
                case "pos"->((ObjectNode)n.path("evidence").get(0)).put("pos","noun");
                case "textType"->n.put("rawPos",false);
                case "numberOverflow"->n.put("sourceOrdinal",Long.MAX_VALUE);
                case "locatorTraversal"->((ObjectNode)n.path("sourceLocator")).put("bank","../term_bank_1.json");
                case "redirect"->n.put("relation","REDIRECT");
            }
            Files.writeString(root.resolve(file),json(n)+"\n");BundleFixtures.rehash(root);
            assertThrows(DictionaryFailure.class,()->new BundleValidator().validate(root),kind);
        }
    }
    @Test void productionBudgetsAndRootJunctionAreRejectedBeforeReadingPayloads()throws Exception{
        Path line=temp.resolve("oversized.jsonl");Files.writeString(line,"{\"x\":\""+"x".repeat(512*1024)+"\"}\n");assertThrows(DictionaryFailure.class,()->BundleValidator.rows(line,n->{}));
        Path root=BundleFixtures.create(temp.resolve("oversized-bundle"),1);Path payload=root.resolve("quality-report.json");Files.delete(payload);
        try(var channel=java.nio.channels.FileChannel.open(payload,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,StandardOpenOption.SPARSE)){channel.position(1024L*1024*1024);channel.write(java.nio.ByteBuffer.wrap(new byte[]{10}));}
        assertEquals("OALD_BUNDLE_BUDGET",assertThrows(DictionaryFailure.class,()->new BundleValidator().validate(root)).code);
        if(System.getProperty("os.name").startsWith("Windows")){
            Path link=temp.toRealPath().resolve("junction");assertEquals(0,new ProcessBuilder("cmd","/c","mklink","/J",link.toString(),root.toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start().waitFor());
            try{assertThrows(DictionaryFailure.class,()->new BundleValidator().validate(link));assertThrows(DictionaryFailure.class,()->new BundleValidator().freeze(link));}finally{Files.delete(link);}
        }
    }

}
