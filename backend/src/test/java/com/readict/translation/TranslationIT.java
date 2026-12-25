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
    @org.springframework.test.context.bean.override.mockito.MockitoBean com.readict.lexical.core.DictionaryProvider dictionary;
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
        for(UUID user:users){jdbc.update("DELETE FROM user_favorite_word WHERE user_id=?",bytes(user));jdbc.update("DELETE FROM user_settings WHERE user_id=?",bytes(user));jdbc.update("DELETE FROM app_user WHERE id=?",bytes(user));deleteTree(STORAGE.resolve("users").resolve(user.toString()));}
    }
    private com.readict.translation.api.TranslationDtos.Request passage(Seed seed,String text,int start,int end){
        return new com.readict.translation.api.TranslationDtos.Request("PASSAGE",seed.bookId(),"en","zh-CN",null,new com.readict.translation.api.TranslationDtos.PassageSource(seed.artifactId(),HREF,List.of(new com.readict.translation.api.TranslationDtos.Segment("b-1",start,end)),text));
    }
    private com.readict.translation.api.TranslationDtos.Request explanation(Seed seed, int start, int end, String surface) {
        String sentence = "The children see children.";
        var source = new com.readict.lexical.api.DictionaryLookupDtos.SourceContext(seed.artifactId(), HREF, "b-1",
                0, 26, sentence, surface, start, end, "epubcfi(/6/2)", "epubcfi(/6/2)",
                new com.readict.lexical.api.DictionaryLookupDtos.Quote(sentence, "", " 100%_!"));
        return new com.readict.translation.api.TranslationDtos.Request("WORD_EXPLANATION", seed.bookId(), "en", "zh-CN", source, null);
    }

    @Test void wordExplanationReusesQuotaAndReceiptsWithoutWritingTranslationOrFavoriteData() throws Exception {
        config.setPersistResults(true);
        var owner = seed();
        var another = newUser();
        var first = explanation(owner, 4, 12, "children");
        var second = explanation(owner, 17, 25, "children");
        var text = first.wordSource().sentence();
        var key = UUID.randomUUID();
        org.mockito.Mockito.when(dictionary.lookup("children", null))
                .thenReturn(new com.readict.lexical.core.DictionaryProvider.LookupResult("NOT_FOUND", "children", null, null, null));
        org.mockito.Mockito.when(provider.explainWord(text, 4, 12)).thenAnswer(invocation -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return new com.readict.translation.domain.TranslationProvider.Result("这里指孩子们。", "qwen-flash", null, null);
        });
        org.mockito.Mockito.when(provider.explainWord(text, 17, 25))
                .thenReturn(new com.readict.translation.domain.TranslationProvider.Result("这里指其他孩子。", "qwen-flash", null, null));
        assertThatThrownBy(() -> translations.translate(another, key, first)).isInstanceOf(ApiProblem.class)
                .extracting("code").isEqualTo("BOOK_NOT_FOUND");
        assertThatThrownBy(() -> translations.translate(owner.userId(), key, explanation(owner, 4, 12, "forged")))
                .isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("SOURCE_INVALID");
        var result = translations.translate(owner.userId(), key, first);
        assertThat(result.translationId()).isNull();
        assertThat(result.text()).isEqualTo("这里指孩子们。");
        assertThat(translations.translate(owner.userId(), key, first).cacheHit()).isTrue();
        assertThat(translations.translate(owner.userId(), UUID.randomUUID(), first).cacheHit()).isTrue();
        assertThatThrownBy(() -> translations.translate(owner.userId(), key, second)).isInstanceOf(ApiProblem.class)
                .extracting("code").isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(translations.translate(owner.userId(), UUID.randomUUID(), second).text()).isEqualTo("这里指其他孩子。");
        assertThat(translations.translate(owner.userId(), UUID.randomUUID(), passage(owner, text, 0, 26)).text()).isEqualTo("测试译文");
        for (String table : List.of("user_favorite_word", "review_profile", "review_task", "review_event")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE user_id=?", Integer.class, bytes(owner.userId()))).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sentence_translation WHERE user_id=?", Integer.class, bytes(owner.userId()))).isEqualTo(1);
        org.mockito.Mockito.verify(provider).explainWord(text, 4, 12);
        org.mockito.Mockito.verify(provider).explainWord(text, 17, 25);
        org.mockito.Mockito.when(dictionary.lookup("children", null))
                .thenReturn(new com.readict.lexical.core.DictionaryProvider.LookupResult("FOUND", "children", null, null, null));
        assertThatThrownBy(() -> translations.translate(owner.userId(), UUID.randomUUID(), first)).isInstanceOf(ApiProblem.class)
                .extracting("code").isEqualTo("WORD_EXPLANATION_NOT_AVAILABLE");
        org.mockito.Mockito.verify(provider).translate(text);
        org.mockito.Mockito.verifyNoMoreInteractions(provider);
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
    private record Example(UUID user,UUID favorite,UUID example) {}
    private Example example(UUID user,String sentence) {
        UUID favorite=UUID.randomUUID(),example=UUID.randomUUID();
        jdbc.update("INSERT INTO user_favorite_word(id,user_id,lemma_key,lemma,first_surface,pos_snapshot,meaning_snapshot,lemma_method,normalization_version,created_at) VALUES(?,?,?,?,?,'noun','测试义项','EXACT','col-normalize-v1',CURRENT_TIMESTAMP(3))",bytes(favorite),bytes(user),favorite.toString(),"harbor","harbor");
        jdbc.update("INSERT INTO favorite_word_context(id,favorite_word_id,context_kind,sentence_snapshot,surface_snapshot,word_start,word_end,book_title_snapshot,created_at) VALUES(?,?,'sentence',?,'harbor',0,6,'Self-authored',CURRENT_TIMESTAMP(3))",bytes(example),bytes(favorite),sentence);
        return new Example(user,favorite,example);
    }
    private com.readict.translation.api.TranslationDtos.Request favorite(Example e) {
        return new com.readict.translation.api.TranslationDtos.Request("FAVORITE_EXAMPLE",null,"en","zh-CN",null,null,new com.readict.translation.api.TranslationDtos.FavoriteSource(e.favorite(),e.example()));
    }
    @Test void favoriteSnapshotsTranslateWithoutAnyBookAndStayInstant() {
        UUID user=newUser(),other=newUser();var a=example(user,"A quiet harbor welcomes the boat.");var b=example(user,"A quiet harbor welcomes the boat.");
        UUID key=UUID.randomUUID();assertThat(translations.translate(user,key,favorite(a)).translationId()).isNull();
        assertThat(translations.translate(user,key,favorite(a)).cacheHit()).isTrue();
        assertThat(translations.translate(user,UUID.randomUUID(),favorite(b)).cacheHit()).isTrue();
        assertThatThrownBy(()->translations.translate(user,key,favorite(b))).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThatThrownBy(()->translations.translate(other,UUID.randomUUID(),favorite(a))).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("FAVORITE_EXAMPLE_NOT_FOUND");
        assertThatThrownBy(()->translations.translate(user,UUID.randomUUID(),favorite(new Example(user,b.favorite(),a.example())))).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("FAVORITE_EXAMPLE_NOT_FOUND");
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).translate("A quiet harbor welcomes the boat.");
        assertThat(jdbc.queryForObject("SELECT translation_snapshot FROM favorite_word_context WHERE id=?",String.class,bytes(a.example()))).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sentence_translation WHERE user_id=?",Integer.class,bytes(user))).isZero();
    }
    @Test void invalidAndPreviouslyTranslatedExamplesNeverCallProvider() {
        UUID user=newUser();var e=example(user,"A harbor.");
        jdbc.update("UPDATE favorite_word_context SET translation_snapshot='历史译文',translation_provider=NULL WHERE id=?",bytes(e.example()));
        assertThatThrownBy(()->translations.translate(user,UUID.randomUUID(),favorite(e))).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("FAVORITE_EXAMPLE_ALREADY_TRANSLATED");
        for(String text:List.of("   ","...", "a".repeat(1001))) {
            var bad=example(user,text);assertThatThrownBy(()->translations.translate(user,UUID.randomUUID(),favorite(bad))).isInstanceOf(ApiProblem.class);
        }
        var mixed=new com.readict.translation.api.TranslationDtos.Request("FAVORITE_EXAMPLE",UUID.randomUUID(),"en","zh-CN",null,null,favorite(e).favoriteSource());
        assertThatThrownBy(()->translations.translate(user,UUID.randomUUID(),mixed)).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("INVALID_REQUEST");
        org.mockito.Mockito.verifyNoInteractions(provider);
    }
    @Test void deletionDuringProviderCallAndCachedReplayRecheckOwnership() {
        UUID user=newUser();var e=example(user,"A boat leaves the harbor.");
        org.mockito.Mockito.when(provider.translate("A boat leaves the harbor.")).thenAnswer(invocation->{
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            jdbc.update("DELETE FROM user_favorite_word WHERE id=?",bytes(e.favorite()));
            return new com.readict.translation.domain.TranslationProvider.Result("船离开港湾。","qwen-mt-flash",null,null);
        });
        UUID key=UUID.randomUUID();assertThatThrownBy(()->translations.translate(user,key,favorite(e))).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("FAVORITE_EXAMPLE_NOT_FOUND");
        assertThatThrownBy(()->translations.translate(user,key,favorite(e))).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("FAVORITE_EXAMPLE_NOT_FOUND");
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).translate("A boat leaves the harbor.");
    }
    @Test void legacySixFieldDigestRemainsReplayable() throws Exception {
        var a=seed();String sentence="The children see children.";
        var wordSource=new com.readict.lexical.api.DictionaryLookupDtos.SourceContext(a.artifactId(),HREF,"b-1",0,sentence.length(),sentence,"children",4,12,"epubcfi(/6/2!/4/2/1:4)","epubcfi(/6/2!/4/2/1:0)",new com.readict.lexical.api.DictionaryLookupDtos.Quote(sentence,""," 100%_!"));
        for(var body:List.of(passage(a,"children",4,12),new com.readict.translation.api.TranslationDtos.Request("WORD_SENTENCE",a.bookId(),"en","zh-CN",wordSource,null))) {
        UUID key=UUID.randomUUID();translations.translate(a.userId(),key,body);
        var old=new LinkedHashMap<String,Object>();old.put("kind",body.kind());old.put("bookId",body.bookId());old.put("sourceLang",body.sourceLang());old.put("targetLang",body.targetLang());old.put("wordSource",body.wordSource());old.put("passageSource",body.passageSource());
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(com.readict.lexical.core.DictionaryJson.json(List.of("m07-request-v1",old)).getBytes(StandardCharsets.UTF_8));
        assertThat(jdbc.queryForObject("SELECT request_hash FROM translation_request WHERE user_id=? AND request_id=?",byte[].class,bytes(a.userId()),bytes(key))).isEqualTo(digest);
        jdbc.update("UPDATE translation_request SET request_hash=? WHERE user_id=? AND request_id=?",digest,bytes(a.userId()),bytes(key));
        assertThat(translations.translate(a.userId(),key,body).cacheHit()).isTrue();
        }
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).translate("children");
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).translate(sentence);
    }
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
