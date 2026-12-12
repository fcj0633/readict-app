package com.readict.lexical.core;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import static com.readict.lexical.core.DictionaryJson.*;

/** Production OALD10 contract validation. No Spring, database or Python installation required. */
public final class BundleValidator {
    public static final List<String> FILES=List.of("entries.jsonl","senses.jsonl","forms.jsonl","quality-report.json");
    static final Set<String> POS=Set.of("noun","verb","adjective","adverb","pronoun","preposition","conjunction","determiner","interjection","auxiliary","number","unknown");
    static final Map<String,Set<String>> TAGS=Map.of("noun",Set.of("NNS","NNPS"),"verb",Set.of("VBD","VBN","VBG","VBZ"),"auxiliary",Set.of("VBD","VBN","VBG","VBZ"),"adjective",Set.of("JJR","JJS"),"adverb",Set.of("RBR","RBS"));
    static final String SCHEMA="readict-oald10-bundle-1";
    static final int LINE=512*1024;
    static void fields(JsonNode n,String names){Set<String> actual=new HashSet<>();n.propertyNames().forEach(actual::add);check(n.isObject()&&actual.equals(Set.of(names.split(" "))),"OALD_FIELDS");}
    static String str(JsonNode n,String key,int max){JsonNode v=n.path(key);check(v.isString()&&!v.asText().isEmpty()&&v.asText().codePointCount(0,v.asText().length())<=max,"OALD_STRING:"+key);return v.asText();}
    static long num(JsonNode n,String key){JsonNode v=n.path(key);check(v.isIntegralNumber()&&v.canConvertToLong()&&v.asLong()>=0&&v.asLong()<=Integer.MAX_VALUE,"OALD_NUMBER:"+key);return v.asLong();}
    static String fileHash(Path p)throws Exception{MessageDigest d=MessageDigest.getInstance("SHA-256");try(InputStream in=Files.newInputStream(p)){byte[]b=new byte[1024*1024];int n;while((n=in.read(b))!=-1)d.update(b,0,n);}return HexFormat.of().formatHex(d.digest());}
    static JsonNode read(Path p)throws Exception{List<JsonNode> values=new ArrayList<>();rows(p,values::add);check(values.size()==1,"OALD_SINGLE_OBJECT");return values.getFirst();}
    public static void rows(Path p,Consumer<JsonNode> action){
        try {
        try(InputStream in=new BufferedInputStream(Files.newInputStream(p))){ByteArrayOutputStream b=new ByteArrayOutputStream();int c;while((c=in.read())!=-1){if(c==10){check(b.size()>0,"OALD_EMPTY_LINE");String s=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(b.toByteArray())).toString();check(!s.startsWith("\ufeff")&&s.indexOf('\r')<0,"OALD_FRAMING");JsonNode n;try{n=parse(s);}catch(DictionaryFailure e){throw e;}catch(RuntimeException e){throw new DictionaryFailure("INVALID_JSON_OR_UTF8");}check(n.isObject(),"OALD_OBJECT");action.accept(n);b.reset();}else{check(b.size()<LINE,"OALD_LINE_BUDGET");b.write(c);}}check(b.size()==0,"OALD_FINAL_LF");}
        } catch(RuntimeException e){throw e;} catch(Exception e){throw new DictionaryFailure("INVALID_JSON_OR_UTF8");}
    }
    static JsonNode resource(String name)throws Exception{try(var in=BundleValidator.class.getResourceAsStream("/lexical/oald10/"+name)){check(in!=null,"OALD_RESOURCE_MISSING");return parse(new String(in.readAllBytes(),StandardCharsets.UTF_8));}}
    public static boolean supported(JsonNode m){return m.path("schemaVersion").asText().equals(SCHEMA)&&m.path("provider").asText().equals("local-oald10")&&m.path("normalizationVersion").asText().equals("lexical-normalize-v1")&&m.path("converterVersion").asText().equals("oald10-import-1.0.2")&&m.path("morphologyVersion").asText().equals("lemminflect-0.2.3-corroborated-v1")&&m.path("rulesVersion").asText().equals("oald10-structure-v3")&&m.path("policyVersion").asText().equals("oald10-policy-v1")&&m.path("quality").path("technicalEligible").asBoolean();}
    static void sha(String v){check(v.matches("[a-f0-9]{64}"),"OALD_SHA256");}
    static void locator(JsonNode n){fields(n,"bank row ownerPath sequence recordHash");check(str(n,"bank",80).matches("term_bank_[1-9][0-9]*\\.json"),"OALD_LOCATOR");num(n,"row");num(n,"sequence");check(n.path("ownerPath").isString()&&n.path("ownerPath").asText().length()<=1024,"OALD_OWNER");sha(str(n,"recordHash",64));}
    static List<Object> entryTuple(String dataset,JsonNode loc){return List.of("oald10-entry-v1",dataset,loc.path("bank").asText(),loc.path("row").asLong(),loc.path("ownerPath").asText());}
    static List<Object> senseTuple(String entry,String path){return List.of("oald10-sense-v1",entry,path);}
    static List<Object> tuples(JsonNode files){List<Object> result=new ArrayList<>();for(JsonNode f:files)result.add(List.of(f.path("name").asText(),f.path("sizeBytes").asLong(),f.path("sha256").asText()));return result;}
    static final class Entry {String key;JsonNode locator;long senses;Set<String> pos=new HashSet<>(),paths=new HashSet<>();Entry(String k){key=k;}}
    public record Validated(Path root, JsonNode manifest) {}
    public Validated validate(Path input) {
        try {
        Path root=input.toAbsolutePath().normalize();
        check(!root.getFileName().toString().endsWith(".partial")&&!Files.exists(root.resolve(".partial")),"PARTIAL_BUNDLE");
        check(Files.isDirectory(root)&&!Files.isSymbolicLink(root)&&root.toAbsolutePath().normalize().equals(root.toRealPath()),"OALD_ROOT");Set<String> names=new HashSet<>();long bytes=0;
        try(var stream=Files.list(root)){for(Path p:stream.toList()){check(Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&!Files.isSymbolicLink(p),"OALD_SYMLINK");names.add(p.getFileName().toString());bytes+=Files.size(p);}}
        Set<String> expected=new HashSet<>(FILES);expected.add("manifest.json");check(names.equals(expected),"OALD_FILES");check(bytes<=1024L*1024*1024,"OALD_BUNDLE_BUDGET");check(Files.size(root.resolve("manifest.json"))<=LINE,"OALD_MANIFEST_BUDGET");
        BundleSchema schema=new BundleSchema(resource("schema.json"));JsonNode m=read(root.resolve("manifest.json"));schema.validate("manifest",m);fields(m,"schemaVersion provider source datasetVersion converterVersion normalizationVersion morphologyVersion rulesVersion identityHash datasetId counts files contentHash quality policyVersion");
        check(m.path("schemaVersion").asText().equals(SCHEMA)&&m.path("provider").asText().equals("local-oald10")&&m.path("converterVersion").asText().equals("oald10-import-1.0.2")&&m.path("normalizationVersion").asText().equals("lexical-normalize-v1")&&m.path("morphologyVersion").asText().equals("lemminflect-0.2.3-corroborated-v1")&&m.path("rulesVersion").asText().equals("oald10-structure-v3")&&m.path("policyVersion").asText().equals("oald10-policy-v1"),"OALD_VERSION");
        check(str(m,"datasetVersion",64).matches("[\\x21-\\x7e]+"),"OALD_RELEASE");
        JsonNode source=m.path("source");fields(source,"files sourceHash packageRevision packageMetadata versionStatus bankCount bankRows");
        List<String> sourceNames=new ArrayList<>();Set<Integer> banks=new TreeSet<>();
        for(JsonNode f:source.path("files")){fields(f,"name sizeBytes sha256");String name=str(f,"name",80);check(name.matches("(?:index|(?:term|tag|term_meta)_bank_[1-9][0-9]*)\\.json"),"OALD_SOURCE_PATH");num(f,"sizeBytes");sha(str(f,"sha256",64));sourceNames.add(name);if(name.startsWith("term_bank_"))banks.add(Integer.parseInt(name.substring(10,name.length()-5)));}
        check(sourceNames.equals(sourceNames.stream().distinct().sorted().toList()),"OALD_SOURCE_ORDER");check(banks.size()==num(source,"bankCount"),"OALD_BANK_COUNT");int bn=1;for(int b:banks)check(b==bn++,"OALD_BANK_SEQUENCE");
        check(sourceNames.contains("index.json")&&!banks.isEmpty()&&source.path("packageMetadata").path("format").isIntegralNumber()&&source.path("packageMetadata").path("format").asInt()==3&&source.path("versionStatus").asText().equals("PACKAGE_DECLARATION"),"OALD_SOURCE_METADATA");
        Map<String,Long> offsets=new HashMap<>();long sourceRows=0;Set<String> rowNames=new HashSet<>();source.path("bankRows").propertyNames().forEach(rowNames::add);
        check(rowNames.equals(banks.stream().map(b->"term_bank_"+b+".json").collect(java.util.stream.Collectors.toSet())),"OALD_BANK_ROWS");
        for(int b:banks){String name="term_bank_"+b+".json";offsets.put(name,sourceRows);sourceRows+=num(source.path("bankRows"),name);}
        check(hash(tuples(source.path("files"))).equals(source.path("sourceHash").asText()),"OALD_SOURCE_HASH");
        List<Object> identityTuple=List.of(SCHEMA,source.path("sourceHash").asText(),m.path("datasetVersion").asText(),m.path("converterVersion").asText(),m.path("normalizationVersion").asText(),m.path("morphologyVersion").asText(),m.path("rulesVersion").asText());
        check(hash(identityTuple).equals(m.path("identityHash").asText())&&identity(identityTuple).toString().equals(m.path("datasetId").asText()),"OALD_DATASET_ID");
        check(m.path("files").isArray()&&m.path("files").size()==FILES.size(),"OALD_PAYLOAD_FILES");int fi=0;
        for(JsonNode f:m.path("files")){fields(f,"name sizeBytes sha256");String name=FILES.get(fi++);check(f.path("name").asText().equals(name)&&num(f,"sizeBytes")==Files.size(root.resolve(name))&&fileHash(root.resolve(name)).equals(f.path("sha256").asText()),"OALD_PAYLOAD_HASH");}
        fields(m.path("quality"),"technicalEligible");check(hash(tuples(m.path("files"))).equals(m.path("contentHash").asText())&&m.path("quality").path("technicalEligible").isBoolean()&&m.path("quality").path("technicalEligible").asBoolean(),"OALD_CONTENT_HASH");
        Map<String,Entry> entries=new HashMap<>();Set<String> entryKeys=new HashSet<>(),locators=new HashSet<>();Set<Long> includedRows=new HashSet<>();long[]order={-1,-1};
        Map<String,String> sourceRecords=new HashMap<>();
        rows(root.resolve("entries.jsonl"),e->{schema.validate("entry",e);fields(e,"entryId entryKey headword lemmaKey sourceOrdinal sectionOrder componentOrder lemmaMethod phonetics sourceLocator");JsonNode loc=e.path("sourceLocator");locator(loc);sourceConsistency(sourceRecords,loc);check(sourceNames.contains(loc.path("bank").asText())&&validPointer(loc.path("ownerPath").asText())&&loc.path("ownerPath").asText().startsWith("/definitions/"),"OALD_ENTRY_LOCATOR");
            long a=num(e,"sourceOrdinal"),b=num(e,"sectionOrder");includedRows.add(a);check(a>order[0]||(a==order[0]&&b>order[1]),"OALD_ENTRY_ORDER");order[0]=a;order[1]=b;check(num(e,"componentOrder")==0,"OALD_COMPONENT");
            String bank=loc.path("bank").asText();check(loc.path("row").asLong()<source.path("bankRows").path(bank).asLong()&&a==offsets.get(bank)+loc.path("row").asLong(),"OALD_SOURCE_ORDINAL");
            String key=str(e,"lemmaKey",128),id=str(e,"entryId",36);check(normalize(str(e,"headword",128)).equals(key)&&e.path("lemmaMethod").asText().equals("SOURCE_HEADWORD"),"OALD_NORMALIZE");
            check(identity(entryTuple(m.path("datasetId").asText(),loc)).toString().equals(id)&&e.path("entryKey").asText().equals("s"+a+":o"+b),"OALD_ENTRY_ID");
            check(!entries.containsKey(id)&&entryKeys.add(str(e,"entryKey",80))&&locators.add(json(entryTuple("",loc))),"OALD_ENTRY_DUPLICATE");
            check(e.path("phonetics").isArray(),"OALD_PHONETICS");for(JsonNode p:e.path("phonetics")){fields(p,"ipa accent");str(p,"ipa",1024);check(Set.of("unknown","en-GB","en-US").contains(p.path("accent").asText()),"OALD_ACCENT");}Entry entry=new Entry(key);entry.locator=loc;entries.put(id,entry);});
        Set<String> senseIds=new HashSet<>(),finished=new HashSet<>();String[]current={null};
        rows(root.resolve("senses.jsonl"),s->{schema.validate("sense",s);fields(s,"senseId entryId senseKey providerOrder pos rawPos zh definitionEn examples labels translationSources sourceLocator");String id=str(s,"entryId",36);check(entries.containsKey(id),"OALD_SENSE_ORPHAN");Entry e=entries.get(id);if(!id.equals(current[0])){check(!finished.contains(id),"OALD_SENSE_ENTRY_ORDER");if(current[0]!=null)finished.add(current[0]);current[0]=id;}
            fields(s.path("sourceLocator"),"sensePath");String path=str(s.path("sourceLocator"),"sensePath",2048);check(validPointer(path)&&owned(path,e.locator.path("ownerPath").asText()),"OALD_SENSE_PATH");String sid=str(s,"senseId",36);check(sid.equals(identity(senseTuple(id,path)).toString())&&senseIds.add(sid)&&e.paths.add(path),"OALD_SENSE_ID");
            check(num(s,"providerOrder")==e.senses&&s.path("senseKey").asText().equals("p"+e.senses),"OALD_SENSE_ORDER");String pos=str(s,"pos",32);check(POS.contains(pos),"OALD_POS");check(s.path("rawPos").isString()&&s.path("rawPos").asText().length()<=128,"OALD_RAW_POS");
            String zh=str(s,"zh",65535);check(zh.getBytes(StandardCharsets.UTF_8).length<=65535&&zh.codePoints().anyMatch(c->(c>=0x3400&&c<=0x9fff)||(c>=0x20000&&c<=0x3134f)),"OALD_CHINESE");
            if(!s.path("definitionEn").isNull())str(s,"definitionEn",65535);for(String k:List.of("examples","labels","translationSources")){check(s.path(k).isArray(),"OALD_ARRAY");for(JsonNode v:s.path(k))check(v.isString()&&!v.asText().isEmpty()&&v.asText().length()<=65535,"OALD_ARRAY_TEXT");}check(!s.path("translationSources").isEmpty(),"OALD_TRANSLATION_SOURCE");e.pos.add(pos);e.senses++;});
        check(!entries.isEmpty()&&entries.values().stream().allMatch(e->e.senses>0),"OALD_ENTRY_NO_SENSE");
        Set<String> formIds=new HashSet<>();String[]previousForm={null};
        rows(root.resolve("forms.jsonl"),f->{schema.validate("form",f);fields(f,"surfaceKey entryId relation priority evidence identityConfirmed");String id=str(f,"entryId",36);check(entries.containsKey(id),"OALD_FORM_ORPHAN");Entry e=entries.get(id);String surface=str(f,"surfaceKey",128),relation=str(f,"relation",32);check(normalize(surface).equals(surface)&&!surface.equals(e.key),"OALD_FORM_KEY");String fk=surface+'\0'+id+'\0'+relation;
            check(formIds.add(fk)&&(previousForm[0]==null||previousForm[0].compareTo(fk)<0),"OALD_FORM_ORDER");previousForm[0]=fk;
            check(Set.of("INFLECTION","REDIRECT","NAVIGATION").contains(relation)&&f.path("identityConfirmed").isBoolean()&&f.path("identityConfirmed").asBoolean()==relation.equals("INFLECTION"),"OALD_FORM_IDENTITY");
            check(f.path("evidence").isArray()&&!f.path("evidence").isEmpty(),"OALD_EVIDENCE");int priority=100;String previous=null;
            for(JsonNode ev:f.path("evidence")){String kind=str(ev,"kind",64),pos=str(ev,"pos",32);check(POS.contains(pos),"OALD_EVIDENCE_POS");String enc=json(ev);check(previous==null||previous.compareTo(enc)<0,"OALD_EVIDENCE_ORDER");previous=enc;
                if(kind.equals("LEMMINFLECT")){fields(ev,"kind pos version lemma tags");check(ev.path("version").asText().equals("0.2.3")&&ev.path("lemma").asText().equals(e.key)&&relation.equals("INFLECTION"),"OALD_LIBRARY_EVIDENCE");check(ev.path("tags").isArray()&&!ev.path("tags").isEmpty(),"OALD_TAGS");List<String> tags=new ArrayList<>();for(JsonNode tag:ev.path("tags")){check(tag.isString()&&TAGS.getOrDefault(pos,Set.of()).contains(tag.asText()),"OALD_INFLECTION_TAG");tags.add(tag.asText());}check(tags.equals(tags.stream().distinct().sorted().toList()),"OALD_TAG_ORDER");}
                else{fields(ev,"kind pos sourceLocator");check(Set.of("SOURCE_NAVIGATION","SOURCE_INFLECTION","SOURCE_FORM_NOTICE","SOURCE_NOUN_PLURAL").contains(kind),"OALD_SOURCE_EVIDENCE");check(!kind.equals("SOURCE_NOUN_PLURAL")||pos.equals("noun"),"OALD_NATIVE_PLURAL_POS");check(!kind.equals("SOURCE_INFLECTION")||pos.equals("verb"),"OALD_NATIVE_VERB_POS");JsonNode loc=ev.path("sourceLocator");sourceConsistency(sourceRecords,loc);fields(loc,"bank row ownerPath sequence recordHash nodePath");check(sourceNames.contains(loc.path("bank").asText()),"OALD_EVIDENCE_BANK");check(loc.path("bank").asText().matches("term_bank_[1-9][0-9]*\\.json"),"OALD_EVIDENCE_BANK");long row=num(loc,"row");check(row<num(source.path("bankRows"),loc.path("bank").asText()),"OALD_EVIDENCE_ROW");num(loc,"sequence");sha(str(loc,"recordHash",64));check(loc.path("ownerPath").isString()&&loc.path("ownerPath").asText().length()<=1024,"OALD_EVIDENCE_OWNER");check(validPointer(str(loc,"nodePath",2048))&&(loc.path("ownerPath").asText().isEmpty()||validPointer(loc.path("ownerPath").asText())&&owned(loc.path("nodePath").asText(),loc.path("ownerPath").asText())),"OALD_EVIDENCE_PATH");}
                if(relation.equals("INFLECTION")){check(!kind.equals("SOURCE_NAVIGATION")&&!pos.equals("unknown")&&e.pos.contains(pos),"OALD_INFLECTION_POS");priority=Math.min(priority,kind.equals("LEMMINFLECT")?20:10);}else{check(relation.equals("NAVIGATION"),"OALD_REDIRECT_NO_ALIAS_EVIDENCE");priority=30;}}
            check(num(f,"priority")==priority,"OALD_PRIORITY");});
        JsonNode counts=m.path("counts"),q=read(root.resolve("quality-report.json"));schema.validate("quality",q);fields(counts,"sourceRows rowsWithEntry entries senses forms");fields(q,"schemaVersion counts inputHash diagnostics relations technicalEligible converterVersion rulesVersion morphologyResources");check(q.path("counts").equals(counts)&&q.path("schemaVersion").asText().equals(SCHEMA)&&q.path("inputHash").asText().equals(source.path("sourceHash").asText())&&q.path("technicalEligible").asBoolean(),"OALD_QUALITY");
        check(q.path("morphologyResources").equals(resource("resource-lock.json"))&&q.path("converterVersion").asText().equals(m.path("converterVersion").asText())&&q.path("rulesVersion").asText().equals(m.path("rulesVersion").asText()),"OALD_QUALITY_LOCK");
        for(String k:List.of("diagnostics","relations")){check(q.path(k).isObject(),"OALD_QUALITY_DIAGNOSTICS");for(String name:q.path(k).propertyNames())num(q.path(k),name);}
        check(num(counts,"sourceRows")==sourceRows,"OALD_SOURCE_ROW_COUNT");
        check(num(counts,"entries")==entries.size()&&num(counts,"senses")==senseIds.size()&&num(counts,"forms")==formIds.size()&&num(counts,"rowsWithEntry")==includedRows.size()&&num(counts,"sourceRows")>=num(counts,"rowsWithEntry"),"OALD_COUNTS");
        return new Validated(root,m);
        } catch(DictionaryFailure e){throw e;} catch(Exception e){throw new DictionaryFailure("BUNDLE_INVALID");}
    }

    static void sourceConsistency(Map<String,String> records,JsonNode loc){String key=loc.path("bank").asText()+":"+loc.path("row").asLong(),value=json(List.of(loc.path("sequence").asLong(),loc.path("recordHash").asText()));String prior=records.putIfAbsent(key,value);check(prior==null||prior.equals(value),"OALD_SOURCE_RECORD_CONFLICT");}
    static boolean validPointer(String value){return value.matches("/definitions/(?:0|[1-9][0-9]*)(?:/(?:content|0|[1-9][0-9]*))*");}
    static boolean owned(String child,String owner){return child.equals(owner)||child.startsWith(owner+"/");}
    public Frozen freeze(Path input){
        Path staging=null;
        try {
            Path root=input.toAbsolutePath().normalize();
            check(Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS)&&root.equals(root.toRealPath()),"OALD_ROOT");
            check(!root.getFileName().toString().endsWith(".partial")&&!Files.exists(root.resolve(".partial")),"PARTIAL_BUNDLE");
            Set<String> expected=new HashSet<>(FILES);expected.add("manifest.json");
            try(var paths=Files.list(root)){check(paths.map(p->p.getFileName().toString()).collect(java.util.stream.Collectors.toSet()).equals(expected),"OALD_FILES");}
            staging=Files.createTempDirectory("readict-oald10-").toRealPath();long total=0;
            for(String name:expected){Path source=root.resolve(name);check(Files.isRegularFile(source,LinkOption.NOFOLLOW_LINKS)&&!Files.isSymbolicLink(source)&&source.equals(source.toRealPath()),"OALD_PATH");
                try(var in=Files.newInputStream(source,LinkOption.NOFOLLOW_LINKS);var out=Files.newOutputStream(staging.resolve(name),StandardOpenOption.CREATE_NEW)){
                    byte[] buffer=new byte[65536];int n;while((n=in.read(buffer))!=-1){total+=n;check(total<=1024L*1024*1024,"OALD_BUNDLE_BUDGET");out.write(buffer,0,n);}
                }
            }
            return new Frozen(validate(staging));
        }catch(Exception e){if(staging!=null)remove(staging);if(e instanceof DictionaryFailure d)throw d;throw new DictionaryFailure("BUNDLE_FREEZE_FAILED");}
    }
    public record Frozen(Validated bundle) implements AutoCloseable {public void close(){remove(bundle.root());}}
    private static void remove(Path root){try(var paths=Files.walk(root)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}catch(IOException e){throw new DictionaryFailure("STAGING_CLEANUP_FAILED");}}
}
