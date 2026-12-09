package com.readict.lexical.core;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;
import static org.junit.jupiter.api.Assertions.*;
import static com.readict.lexical.core.DictionaryJson.*;

class Oald10OfflineContractTest {
    @TempDir Path temp;
    static final Path TOOL=Path.of("../tools/oald10-import");
    @Test void pythonJavaGolden()throws Exception{
        var fixture=parse(Files.readString(TOOL.resolve("fixtures/golden.json")));List<String> mismatch=new ArrayList<>();
        for(var c:fixture.path("normalization")){
            String input=null;if(!c.path("codePoints").isNull()){StringBuilder b=new StringBuilder();for(var cp:c.path("codePoints"))b.appendCodePoint(cp.asInt());input=b.toString();}
            String actual=null;try{actual=normalize(input);}catch(DictionaryFailure ignored){}
            String expected=c.path("expected").isNull()?null:c.path("expected").asText();
            if(!Objects.equals(actual,expected))mismatch.add(c.path("codePoints").toString()+" expected="+expected+" actual="+actual);
        }
        assertEquals(List.of(),mismatch,"Python/Java normalization mismatch");
        for(var c:fixture.path("identity")){assertEquals(c.path("json").asText(),json(c.path("tuple")));assertEquals(c.path("sha256").asText(),hash(c.path("tuple")));assertEquals(c.path("uuid").asText(),identity(c.path("tuple")).toString());}
        String report=System.getProperty("oald10.parity.report");
        if(report!=null)Files.writeString(Path.of(report),json(Map.of("status","PASS","normalizationCases",fixture.path("normalization").size(),"identityCases",fixture.path("identity").size(),"fixtureSha256",Oald10OfflineValidator.fileHash(TOOL.resolve("fixtures/golden.json")),"javaVersion",System.getProperty("java.version"),"unicodeVersion","15.0.0"))+"\n");
    }
    @Test void realFullBundleWhenExplicitlyRequested()throws Exception{
        String bundle=System.getProperty("oald10.bundle");Assumptions.assumeTrue(bundle!=null,"Full dictionary is a private, opt-in input");
        var result=new LinkedHashMap<String,Object>(Oald10OfflineValidator.validate(Path.of(bundle)));
        String second=System.getProperty("oald10.bundle.second");if(second!=null)result.put("second",Oald10OfflineValidator.validate(Path.of(second)));
        String report=System.getProperty("oald10.report");if(report!=null)Files.writeString(Path.of(report),json(result)+"\n");
    }
    Path fixture(String name)throws Exception{
        Path p=Files.createDirectory(temp.resolve(name));
        try(var stream=Files.list(TOOL.resolve("fixtures/synthetic-bundle"))){for(Path f:stream.toList())Files.copy(f,p.resolve(f.getFileName()));}
        return p;
    }
    void reseal(Path root)throws Exception{
        var m=(ObjectNode)parse(Files.readString(root.resolve("manifest.json")));List<Object> tuples=new ArrayList<>();
        for(var f:m.path("files")){var o=(ObjectNode)f;String name=f.path("name").asText();long size=Files.size(root.resolve(name));String sha=Oald10OfflineValidator.fileHash(root.resolve(name));o.put("sizeBytes",size);o.put("sha256",sha);tuples.add(List.of(name,size,sha));}
        m.put("contentHash",hash(tuples));Files.writeString(root.resolve("manifest.json"),json(m)+"\n");
    }
    @Test void syntheticPythonBundleAndBadPackages()throws Exception{
        assertEquals("PASS",Oald10OfflineValidator.validate(TOOL.resolve("fixtures/synthetic-bundle")).get("status"));
        for(String kind:List.of("hash","senseOrphan","formOrphan","identity","duplicate","unicode","path","noChinese")){
            Path p=fixture(kind);
            if(kind.equals("path"))Files.writeString(p.resolve("unexpected"),"x");
            else if(kind.equals("hash"))Files.writeString(p.resolve("senses.jsonl")," ",StandardOpenOption.APPEND);
            else{
                String file=Set.of("formOrphan","identity").contains(kind)?"forms.jsonl":"senses.jsonl";
                var lines=new ArrayList<>(Files.readAllLines(p.resolve(file)));String first=lines.getFirst();
                if(kind.equals("duplicate"))first=first.replaceFirst("\"pos\":","\"pos\":\"noun\",\"pos\":");
                else if(kind.equals("unicode"))first=first.replace("\"zh\":","\"invalid\":\""+Character.toString((char)92)+"ud800\",\"zh\":");
                else{
                    var n=(ObjectNode)parse(first);
                    if(kind.endsWith("Orphan"))n.put("entryId","00000000-0000-0000-0000-000000000000");
                    if(kind.equals("identity"))n.put("identityConfirmed",true);
                    if(kind.equals("noChinese"))n.put("zh","English only");
                    first=json(n);
                }
                lines.set(0,first);Files.writeString(p.resolve(file),String.join("\n",lines)+"\n");reseal(p);
            }
            assertThrows(Exception.class,()->Oald10OfflineValidator.validate(p),kind);
        }
    }
    @Test void framingAndBudgets()throws Exception{
        Path p=temp.resolve("bad.jsonl");
        for(String raw:List.of("{}","\n","{}\r\n","\ufeff{}\n","{\"x\":\""+"a".repeat(512*1024)+"\"}\n")){
            Files.writeString(p,raw);assertThrows(Exception.class,()->Oald10OfflineValidator.rows(p,n->{}));
        }
        if(System.getProperty("os.name").startsWith("Windows")){
            Path target=Files.createDirectory(temp.resolve("junction-target")),link=temp.resolve("junction");
            assertEquals(0,new ProcessBuilder("cmd","/c","mklink","/J",link.toAbsolutePath().toString(),target.toAbsolutePath().toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start().waitFor());
            try{assertThrows(Exception.class,()->Oald10OfflineValidator.validate(link));}finally{Files.delete(link);}
        }
    }
}
