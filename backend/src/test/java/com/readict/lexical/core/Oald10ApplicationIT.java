package com.readict.lexical.core;

import static org.junit.jupiter.api.Assertions.*;
import static com.readict.lexical.core.DictionaryJson.*;
import static com.readict.lexical.core.DictionaryImporter.*;
import java.nio.file.*;
import java.util.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.readict.support.TestDatabaseInitializer;
import com.readict.identity.application.RegistrationService;
import com.readict.lexical.audio.*;
import com.readict.lexical.infrastructure.persistence.mapper.*;

/** Opt-in real OALD/audio/browser acceptance. Never runs against dev or with ordinary mvn test. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers=TestDatabaseInitializer.class)
@org.springframework.test.annotation.DirtiesContext
@EnabledIfSystemProperty(named="oald10.application",matches="true")
class Oald10ApplicationIT {
    @org.springframework.test.context.DynamicPropertySource
    static void acceptanceStorage(org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("readict.library.storage-root",()->Path.of(System.getProperty("oald10.work")).resolve("books/readict_test").toString());
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired DictionaryMapper dictionaries;
    @Autowired DictionaryImporter dictionaryImporter;
    @Autowired AudioMapper audios;
    @Autowired AudioImporter audioImporter;
    @Autowired LocalDictionaryProvider provider;
    @Autowired RegistrationService registration;
    @Autowired com.readict.identity.infrastructure.security.AuthSecrets secrets;
    @Autowired PlatformTransactionManager tm;
    @org.springframework.beans.factory.annotation.Value("${readict.audio.storage-root}") String audioRoot;
    @org.springframework.beans.factory.annotation.Value("${readict.library.storage-root}") String bookRoot;
    @LocalServerPort int port;
    private static final String DATASET="3ebef0c1-175b-8611-98cf-9bc9e33e938b";
    @Test void realApplicationBrowserAndHttp() throws Exception {
        assertEquals("readict_test",jdbc.queryForObject("SELECT DATABASE()",String.class));
        assertTrue(jdbc.queryForObject("SELECT CURRENT_USER()",String.class).startsWith("readict_test_app@"));
        Path work=Path.of(System.getProperty("oald10.work")).toAbsolutePath();Files.createDirectories(work);
        Path media=Path.of(audioRoot).toAbsolutePath().normalize();
        assertTrue(media.startsWith(work) && media.getFileName().toString().equals("readict_test"),"Use a new acceptance-owned audio directory inside work");
        String mediaOwner=System.getProperty("oald10.media-owner",UUID.randomUUID().toString());UUID.fromString(mediaOwner);
        Path marker=media.resolve(".oald10-application-owner");
        if(Files.exists(media)) assertEquals(mediaOwner,Files.readString(marker),"Refuse media not owned by this acceptance run");
        else { Files.createDirectories(media);Files.writeString(marker,mediaOwner,StandardOpenOption.CREATE_NEW); }
        assertFalse(bookRoot.isBlank(),"Acceptance must override the deliberately disabled test book storage");
        var before=dictionaries.active();var audioBefore=audios.active();byte[] original=(byte[])before.get("dataset_id"),audioOriginal=(byte[])audioBefore.get("dataset_id");
        long dv=-1,av=-1;String audioId=null;boolean createdAudio=false;List<UUID> users=new ArrayList<>();
        Map<String,Object> report=new LinkedHashMap<>();report.put("dictionaryBefore",number(before,"version"));report.put("audioBefore",number(audioBefore,"version"));
        try {
            assertEquals("4d5b65df48690f53052dcc4983bd82d49bba5c2c0f240af1c141a0850f26b78b",parse((String)dictionaries.dataset(bytes(DATASET)).get("manifest")).path("contentHash").asString());
            dv=((Number)dictionaryImporter.activate(DATASET,number(before,"version")).get("activeVersion")).longValue();
            try(var frozen=new AudioBundleValidator().freezeForImport(Path.of(System.getProperty("oald10.audio")),true)) {
                var bundle=frozen.bundle();audioId=bundle.manifest().path("datasetId").asString();
                assertNull(audios.dataset(bytes(audioId)),"Acceptance requires a previously absent audio dataset");createdAudio=true;
                long start=System.nanoTime();report.put("audioImport",audioImporter.importBundle(bundle,false));report.put("audioImportSeconds",(System.nanoTime()-start)/1e9);
                av=((Number)audioImporter.activate(audioId,number(audioBefore,"version"),true).get("activeVersion")).longValue();
            }
            List<String> emails=new ArrayList<>();for(int i=0;i<2;i++){
                String email="it_oald03_"+UUID.randomUUID()+"@example.com";emails.add(email);
                users.add(registration.register("email",email,"Readict12345","127.0.0.83").id());
            }
            Path story=createStory(work);
            Path config=work.resolve("runtime.json");Files.writeString(config,json(Map.of("port",port,"emails",emails,"password","Readict12345","work",work.toString(),"epub",story.toString(),"playwright",System.getProperty("oald10.playwright"))));
            var process=new ProcessBuilder("node",System.getProperty("oald10.browser"),config.toString()).redirectErrorStream(true).redirectOutput(work.resolve("browser.log").toFile()).start();
            if(!process.waitFor(12,java.util.concurrent.TimeUnit.MINUTES)) {
                process.descendants().forEach(ProcessHandle::destroy);process.destroy();
                if(!process.waitFor(5,java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly();
                fail("Browser acceptance timeout; stopped acceptance-owned runner");
            }
            assertEquals(0,process.exitValue(),"See private browser.log");
            var session=parse(Files.readString(work.resolve("http-session.json")));
            var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();List<Object> samples=new ArrayList<>();
            for(boolean cold:new boolean[]{true,false}) {
                if(!cold) for(var query:session.path("queries")) sendQuery(client,session,query);
                for(int round=0;round<5;round++)for(var query:session.path("queries")){
                if(cold)provider.clearCache();long start=System.nanoTime();
                var response=sendQuery(client,session,query);
                double ms=(System.nanoTime()-start)/1e6;assertEquals(200,response.statusCode());var value=parse(response.body());int senses=0;for(var region:value.path("regions"))senses+=region.path("senses").size();
                samples.add(Map.of("query",query.path("word").asString(),"coldDictionaryCache",cold,"round",round,"ms",ms,"regions",value.path("regions").size(),"senses",senses));
            }
            }
            report.put("httpWarmupRequests",session.path("queries").size());
            report.put("httpSamples",samples);report.put("status","PASS");
        } finally {
            final long ownedD=dv,ownedA=av;final String ownedAudio=audioId;
            new TransactionTemplate(tm).executeWithoutResult(tx->{
                // Check both pointers before restoring either. External changes stop restoration and cleanup.
                var d=dictionaries.lockActive();var a=audios.lockActive();
                assertEquals(ownedD>=0?ownedD:number(before,"version"),number(d,"version"));
                assertArrayEquals(ownedD>=0?bytes(DATASET):original,(byte[])d.get("dataset_id"));
                assertEquals(ownedA>=0?ownedA:number(audioBefore,"version"),number(a,"version"));
                assertArrayEquals(ownedA>=0?bytes(ownedAudio):audioOriginal,(byte[])a.get("dataset_id"));
                if(ownedD>=0)assertEquals(1,dictionaries.activate(original,ownedD));
                if(ownedA>=0)assertEquals(1,audios.activate(audioOriginal,ownedA));
            });
            for(UUID user:users) cleanupUser(user);
            if(createdAudio){jdbc.update("DELETE FROM dictionary_audio_mapping WHERE dataset_id=?",bytes(audioId));jdbc.update("DELETE FROM dictionary_audio_asset WHERE dataset_id=?",bytes(audioId));jdbc.update("DELETE FROM dictionary_audio_dataset WHERE id=?",bytes(audioId));}
            deleteOwned(media,work);
            report.put("dictionaryAfter",number(dictionaries.active(),"version"));report.put("audioAfter",number(audios.active(),"version"));
            Files.writeString(work.resolve("application-results.json"),json(report));
        }
    }
    private HttpResponse<String> sendQuery(HttpClient client,JsonNode session,JsonNode query) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/dictionary/lookups"))
                .header("Cookie",session.path("cookie").asString()).header("X-CSRF-TOKEN",session.path("csrf").asString())
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(json(query.path("body"))))
                .build(),HttpResponse.BodyHandlers.ofString());
    }
    private static Path createStory(Path work) throws java.io.IOException {
        Path epub=work.resolve("self-authored.epub");
        String base="/oald10/application-story/";
        try(var zip=new java.util.zip.ZipOutputStream(Files.newOutputStream(epub))) {
            for(String name:List.of("mimetype","META-INF/container.xml","OEBPS/content.opf","OEBPS/ch1.xhtml","OEBPS/ch2.xhtml","OEBPS/nav.xhtml")) {
                byte[] content;
                try(var stream=Objects.requireNonNull(Oald10ApplicationIT.class.getResourceAsStream(base+name))) { content=stream.readAllBytes(); }
                var entry=new java.util.zip.ZipEntry(name);
                if(name.equals("mimetype")) {
                    var crc=new java.util.zip.CRC32();crc.update(content);
                    entry.setMethod(java.util.zip.ZipEntry.STORED);entry.setSize(content.length);entry.setCrc(crc.getValue());
                }
                zip.putNextEntry(entry);zip.write(content);zip.closeEntry();
            }
        }
        try(var stream=Objects.requireNonNull(Oald10ApplicationIT.class.getResourceAsStream(base+"text.txt"))) { Files.copy(stream,work.resolve("text.txt"),StandardCopyOption.REPLACE_EXISTING); }
        return epub;
    }
    private void cleanupUser(UUID user) {
        String email=jdbc.queryForObject("SELECT email FROM app_user WHERE id=?",String.class,bytes(user.toString()));
        jdbc.update("DELETE FROM rate_bucket WHERE key_hmac=?",secrets.rate(email));
        var books=jdbc.queryForList("SELECT id FROM book WHERE user_id=?",bytes(user.toString()));
        jdbc.update("DELETE FROM translation_request WHERE user_id=?",bytes(user.toString()));jdbc.update("DELETE FROM sentence_translation WHERE user_id=?",bytes(user.toString()));
        jdbc.update("DELETE FROM spring_session WHERE principal_name=?",user.toString());jdbc.update("DELETE FROM mutation_receipt WHERE user_id=?",bytes(user.toString()));jdbc.update("DELETE FROM user_favorite_word WHERE user_id=?",bytes(user.toString()));
        jdbc.update("DELETE FROM review_profile WHERE user_id=?",bytes(user.toString()));
        jdbc.update("DELETE FROM review_user_state WHERE user_id=?",bytes(user.toString()));
        for(var row:books){byte[] id=(byte[])row.get("id");jdbc.update("UPDATE book SET active_artifact_id=NULL WHERE id=?",id);jdbc.update("DELETE FROM reading_progress WHERE book_id=?",id);jdbc.update("DELETE FROM book_chapter WHERE artifact_id IN(SELECT id FROM book_artifact WHERE book_id=?)",id);jdbc.update("DELETE FROM book_artifact WHERE book_id=?",id);jdbc.update("DELETE FROM import_task WHERE book_id=?",id);jdbc.update("DELETE FROM book WHERE id=?",id);}
        jdbc.update("DELETE FROM user_settings WHERE user_id=?",bytes(user.toString()));jdbc.update("DELETE FROM app_user WHERE id=?",bytes(user.toString()));
        try { deleteOwned(Path.of(bookRoot).resolve("users").resolve(user.toString()),Path.of(bookRoot)); }
        catch(java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }
    private static void deleteOwned(Path target,Path root) throws java.io.IOException {
        target=target.toAbsolutePath().normalize();root=root.toAbsolutePath().normalize();
        assertTrue(target.startsWith(root) && !target.equals(root));
        if(!Files.exists(target))return;
        assertTrue(target.toRealPath().startsWith(root.toRealPath()) && !target.toRealPath().equals(root.toRealPath()));
        try(var paths=Files.walk(target)) { for(Path p:paths.sorted(Comparator.reverseOrder()).toList()) {
            assertFalse(Files.isSymbolicLink(p));Files.delete(p);
        } }
    }
}
