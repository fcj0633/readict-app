package com.readict.translation;

import static org.assertj.core.api.Assertions.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import com.readict.identity.api.UserView;
import com.readict.identity.application.RegistrationService;
import com.readict.identity.domain.ReadictPrincipal;
import com.readict.library.application.ImportService;
import com.readict.shared.web.ApiProblem;
import com.readict.support.TestDatabaseInitializer;

/** CR6 two-state favorites, attached examples, transaction replay and ownership on readict_test. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "readict.auth.rate-hmac-key=translation-integration-rate-secret-0000000000000000",
        "readict.verification.hmac-key=translation-integration-code-secret-0000000000000000"})
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@ContextConfiguration(initializers = TestDatabaseInitializer.class)
class TranslationIT {
    private static final String HREF = "OEBPS/Text/ch1.xhtml";
    private static final Path STORAGE = createStorage();

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) { registry.add("readict.library.storage-root", STORAGE::toString); }

    private static Path createStorage() {
        try { Path root = Files.createTempDirectory("readict-favorites-it").resolve("readict_test"); Files.createDirectories(root); return root; }
        catch (IOException ex) { throw new UncheckedIOException(ex); }
    }

    @Autowired DataSource dataSource;
    @Autowired com.readict.identity.infrastructure.security.AuthSecrets secrets;
    @Autowired RegistrationService registration;
    @Autowired com.readict.translation.application.TranslationService translations;
    @Autowired com.readict.translation.infrastructure.TranslationProperties config;
    @org.springframework.test.context.bean.override.mockito.MockitoBean com.readict.translation.domain.TranslationProvider provider;
    private JdbcTemplate jdbc;
    private final Set<UUID> users=new HashSet<>(),books=new HashSet<>();
    @BeforeEach void setup() throws Exception {
        jdbc=new JdbcTemplate(dataSource);
        try(var c=dataSource.getConnection()){assertThat(c.getCatalog()).isEqualTo("readict_test");assertThat(c.getMetaData().getUserName()).startsWith("readict_test_app@");}
        config.setEnabled(true);config.setPersistResults(false);config.setPerUserHour(60);config.setPerUserDayChars(20000);config.setGlobalDayChars(100000);
        org.mockito.Mockito.when(provider.translate(org.mockito.ArgumentMatchers.anyString())).thenAnswer(invocation -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return new com.readict.translation.domain.TranslationProvider.Result("测试译文","qwen-mt-flash",null,null);
        });
    }
    @AfterEach void cleanup() {
        config.setEnabled(false);
        assertThat(jdbc.queryForObject("SELECT DATABASE()",String.class)).isEqualTo("readict_test");
        for(UUID user:users){
            byte[] key=secrets.rate(user.toString());
            for(var row:jdbc.queryForList("SELECT counter,reserved_chars,window_start FROM rate_bucket WHERE scope='translation-user-day' AND key_hmac=?",key))
                jdbc.update("UPDATE rate_bucket SET counter=counter-?,reserved_chars=reserved_chars-? WHERE scope='translation-global-day' AND key_hmac=? AND window_start=? AND counter>=? AND reserved_chars>=?",row.get("counter"),row.get("reserved_chars"),secrets.rate("global"),row.get("window_start"),row.get("counter"),row.get("reserved_chars"));
            jdbc.update("DELETE FROM rate_bucket WHERE scope IN('translation-user-day','translation-user-hour') AND key_hmac=?",key);
            jdbc.update("DELETE FROM translation_request WHERE user_id=?",bytes(user));jdbc.update("DELETE FROM sentence_translation WHERE user_id=?",bytes(user));}
        for(UUID book:books){jdbc.update("UPDATE book SET active_artifact_id=NULL WHERE id=?",bytes(book));jdbc.update("DELETE FROM book_chapter WHERE artifact_id IN(SELECT id FROM book_artifact WHERE book_id=?)",bytes(book));jdbc.update("DELETE FROM book_artifact WHERE book_id=?",bytes(book));jdbc.update("DELETE FROM book WHERE id=?",bytes(book));}
        for(UUID user:users){jdbc.update("DELETE FROM user_settings WHERE user_id=?",bytes(user));jdbc.update("DELETE FROM app_user WHERE id=?",bytes(user));deleteTree(STORAGE.resolve("users").resolve(user.toString()));}
    }
    private com.readict.translation.api.TranslationDtos.Request passage(Seed seed,String text,int start,int end){
        return new com.readict.translation.api.TranslationDtos.Request("PASSAGE",seed.bookId(),"en","zh-CN",null,new com.readict.translation.api.TranslationDtos.PassageSource(seed.artifactId(),HREF,List.of(new com.readict.translation.api.TranslationDtos.Segment("b-1",start,end)),text));
    }
    @Test void replayCacheAndUserIsolation() throws Exception {
        var a=seed();var b=seed();var request=passage(a,"children",4,12);UUID key=UUID.randomUUID();
        var first=translations.translate(a.userId(),key,request);assertThat(first.translationId()).isNull();
        assertThat(translations.translate(a.userId(),key,request).cacheHit()).isTrue();
        assertThat(translations.translate(a.userId(),UUID.randomUUID(),request).cacheHit()).isTrue();
        translations.translate(b.userId(),UUID.randomUUID(),passage(b,"children",4,12));
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(2)).translate("children");
        assertThatThrownBy(()->translations.translate(a.userId(),key,passage(a,"The",0,3))).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sentence_translation WHERE user_id=?",Integer.class,bytes(a.userId()))).isZero();
    }
    @Test void rejectsUntrustedSourcesBeforeProvider() throws Exception {
        var a=seed();var stranger=newUser();
        assertThatThrownBy(()->translations.translate(stranger,UUID.randomUUID(),passage(a,"children",4,12))).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("BOOK_NOT_FOUND");
        assertThatThrownBy(()->translations.translate(a.userId(),UUID.randomUUID(),passage(a,"forged",4,12))).isInstanceOf(ApiProblem.class);
        org.mockito.Mockito.verifyNoInteractions(provider);
    }
    @Test void persistentCacheSnapshotExpiryAndDisabledGate() throws Exception {
        config.setPersistResults(true);var a=seed();var request=passage(a,"children",4,12);UUID key=UUID.randomUUID();
        var result=translations.translate(a.userId(),key,request);assertThat(result.translationId()).isNotNull();
        assertThat(translations.snapshot(a.userId(),result.translationId(),"children")).isNotNull();
        assertThat(translations.snapshot(newUser(),result.translationId(),"children")).isNull();
        assertThat(translations.snapshot(a.userId(),result.translationId(),"wrong")).isNull();
        assertThat(translations.translate(a.userId(),UUID.randomUUID(),request).cacheHit()).isTrue();
        config.setPersistResults(false);assertThat(translations.snapshot(a.userId(),result.translationId(),"children")).isNull();
        config.setPersistResults(true);jdbc.update("UPDATE sentence_translation SET expires_at='2000-01-01' WHERE user_id=?",bytes(a.userId()));
        assertThatThrownBy(()->translations.translate(a.userId(),key,request)).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("TRANSLATION_RESULT_EXPIRED");
    }
    @Test void singleFlightAndUnknownNeverResends() throws Exception {
        var a=seed();var request=passage(a,"children",4,12);var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        org.mockito.Mockito.when(provider.translate("children")).thenAnswer(i->{entered.countDown();release.await(3,java.util.concurrent.TimeUnit.SECONDS);return new com.readict.translation.domain.TranslationProvider.Result("孩子们","qwen-mt-flash",1L,1L);});
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var one=pool.submit(()->translations.translate(a.userId(),UUID.randomUUID(),request));assertThat(entered.await(3,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var two=pool.submit(()->translations.translate(a.userId(),UUID.randomUUID(),request));Thread.sleep(100);release.countDown();
            assertThat(one.get().text()).isEqualTo(two.get().text());org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).translate("children");
        }
        UUID unknown=UUID.randomUUID();var different=passage(a,"The",0,3);
        org.mockito.Mockito.when(provider.translate("The")).thenThrow(new ApiProblem(504,"TRANSLATION_TIMEOUT","timeout"));
        assertThatThrownBy(()->translations.translate(a.userId(),unknown,different)).isInstanceOf(ApiProblem.class);
        assertThatThrownBy(()->translations.translate(a.userId(),unknown,different)).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("TRANSLATION_RESULT_UNKNOWN");
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).translate("The");
    }
    @Test void characterQuotaRollsBackReceiptAndBlocksNetwork() throws Exception {
        var a=seed();config.setPerUserDayChars(2);
        assertThatThrownBy(()->translations.translate(a.userId(),UUID.randomUUID(),passage(a,"children",4,12))).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("TRANSLATION_RATE_LIMITED");
        org.mockito.Mockito.verifyNoInteractions(provider);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM translation_request WHERE user_id=?",Integer.class,bytes(a.userId()))).isZero();
    }
    private record Seed(UUID userId, UUID bookId, UUID artifactId) {}
    private Seed seed() throws Exception { return seed(newUser()); }
    private Seed seed(UUID userId) throws Exception {
        UUID bookId = UUID.randomUUID(), artifactId = UUID.randomUUID(), origin = UUID.randomUUID();
        byte[] sourceHash = MessageDigest.getInstance("SHA-256").digest(UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        byte[] artifactHash = MessageDigest.getInstance("SHA-256").digest(bookId.toString().getBytes(StandardCharsets.UTF_8));
        Instant now = Instant.now(); books.add(bookId);
        String indexKey = "users/" + userId + "/artifacts/" + artifactId + "/index.json";
        String epubKey = "users/" + userId + "/artifacts/" + artifactId + "/reader.epub";
        String manifestKey = "users/" + userId + "/artifacts/" + artifactId + "/manifest.json";
        Path indexFile = STORAGE.resolve(indexKey); Files.createDirectories(indexFile.getParent());
        Files.writeString(indexFile, indexJson(), StandardCharsets.UTF_8);
        Files.writeString(STORAGE.resolve(epubKey), "epub", StandardCharsets.UTF_8);
        Files.writeString(STORAGE.resolve(manifestKey), "{}", StandardCharsets.UTF_8);
        jdbc.update("INSERT INTO book(id,user_id,origin_key,source_hash,source_size,title,author,original_filename,status,active_artifact_id,last_read_at,created_at,updated_at) VALUES(?,?,?,?,?,?,NULL,?,?,NULL,?,?,?)",
                bytes(bookId), bytes(userId), bytes(origin), sourceHash, 10L, "Reading Book", "book.epub", "READY", java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
        jdbc.update("INSERT INTO book_artifact(id,book_id,artifact_hash,pipeline_version,epub_storage_key,index_storage_key,manifest_storage_key,cover_storage_key,cover_mime,cover_hash,total_utf16,status,created_at) VALUES(?,?,?,?,?,?,?,NULL,NULL,NULL,?,'READY',?)",
                bytes(artifactId), bytes(bookId), artifactHash, "epub-safe-v1", epubKey, indexKey, manifestKey, 100L, java.sql.Timestamp.from(now));
        jdbc.update("UPDATE book SET active_artifact_id=? WHERE id=?", bytes(artifactId), bytes(bookId));
        byte[] hrefHash = MessageDigest.getInstance("SHA-256").digest(HREF.getBytes(StandardCharsets.UTF_8));
        jdbc.update("INSERT INTO book_chapter(id,artifact_id,spine_index,spine_href,href_hash,title,text_length,cumulative_text_length,created_at) VALUES(?,?,?,?,?,?,?,?,?)",
                bytes(UUID.randomUUID()), bytes(artifactId), 0, HREF, hrefHash, "Chapter 1", 8L, 20L, java.sql.Timestamp.from(now));
        return new Seed(userId, bookId, artifactId);
    }

    private UUID newUser() {
        String email = "it_" + UUID.randomUUID() + "@readict.test";
        var random = java.util.concurrent.ThreadLocalRandom.current();
        String address = "10." + random.nextInt(1, 250) + "." + random.nextInt(1, 250) + "." + random.nextInt(1, 250);
        UserView user = registration.register("email", email, "abc12345", address);
        users.add(user.id()); return user.id();
    }

    private static String indexJson() throws Exception {
        String text = "The children see children. 100%_!";
        var blocks = new ArrayList<Map<String, Object>>();
        for (String block : List.of("b-1", "b-2")) blocks.add(Map.of("blockId", block, "text", text, "utf16Length", 33, "textHash", hash(text),
                "sentences", List.of(Map.of("start", 0, "end", 26, "kind", "SENTENCE"), Map.of("start", 27, "end", 33, "kind", "FRAGMENT"))));
        return com.readict.lexical.core.DictionaryJson.json(Map.of("chapters", List.of(Map.of("spineHref", HREF, "spineIndex", 0, "totalUtf16", 66, "blocks", blocks))));
    }
    private static String hash(String value) throws Exception { return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
    private static String hex(byte[] bytes) { StringBuilder out = new StringBuilder(bytes.length * 2); for (byte value : bytes) out.append(Character.forDigit((value >> 4) & 0xF, 16)).append(Character.forDigit(value & 0xF, 16)); return out.toString(); }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private static void deleteTree(Path path) { if(!Files.exists(path))return;try(var walk=Files.walk(path)){for(var p:walk.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}catch(IOException e){throw new UncheckedIOException(e);} }
}
