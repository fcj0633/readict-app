package com.readict.translation.application;

import static com.readict.favorites.infrastructure.persistence.FavoriteRepository.*;
import java.util.*;
import java.time.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.*;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DuplicateKeyException;
import com.readict.translation.api.TranslationDtos.*;
import com.readict.translation.domain.TranslationProvider;
import com.readict.translation.infrastructure.TranslationProperties;
import com.readict.translation.infrastructure.persistence.TranslationRepository;
import com.readict.identity.application.RateService;
import com.readict.lexical.core.DictionaryJson;
import com.readict.shared.web.ApiProblem;

@Service
public class TranslationService {
    private record Memory(Response value,Instant expiry) {}
    private final TranslationSourceResolver sources;private final TranslationProvider provider;private final TranslationProperties config;
    private final TranslationRepository db;private final TransactionTemplate tx;private final RateService rates;private final Clock clock;
    private final ConcurrentHashMap<String,CompletableFuture<Response>> flights=new ConcurrentHashMap<>();
    private final Map<String,Memory> memory=new LinkedHashMap<>(256,0.75f,true);
    private final Semaphore slots;
    public TranslationService(TranslationSourceResolver s,TranslationProvider p,TranslationProperties c,TranslationRepository d,TransactionTemplate t,RateService r,Clock k){
        sources=s;provider=p;config=c;db=d;tx=new TransactionTemplate(t.getTransactionManager());rates=r;clock=k;slots=new Semaphore(Math.max(1,c.getMaxInflight()));
    }
    public Response translate(UUID user,UUID request,Request body){
        Response response=translateResolved(user,request,body);
        if("FAVORITE_EXAMPLE".equals(body.kind()))sources.requireOwned(user,body);
        return response;
    }
    private Response translateResolved(UUID user,UUID request,Request body){
        if(!config.isEnabled())throw new ApiProblem(503,"TRANSLATION_UNAVAILABLE","翻译功能尚未启用");
        String exact=sources.resolve(user,body);
        boolean explanation = "WORD_EXPLANATION".equals(body.kind());
        boolean persistent = !explanation && config.isPersistResults();
        byte[] cache = explanation
                ? hash(DictionaryJson.json(List.of("word-explanation-v1", exact, body.wordSource().wordStart(), body.wordSource().wordEnd())))
                : hash(DictionaryJson.json(List.of("m07-v1","qwen","qwen-mt-flash","en","zh-CN",exact)));
        byte[] requestHash="FAVORITE_EXAMPLE".equals(body.kind())
            ? hash(DictionaryJson.json(List.of("m07-favorite-request-v1",body,exact)))
            : hash(DictionaryJson.json(List.of("m07-request-v1",new LegacyRequest(body))));
        String key=user+":"+HexFormat.of().formatHex(cache);
        var previous=db.receipt(bytes(user),bytes(request));if(previous!=null)return replay(user,previous,requestHash,key,exact,persistent);
        CompletableFuture<Response> flight=new CompletableFuture<>();var existing=flights.putIfAbsent(key,flight);
        boolean leader=existing==null, acquired=false,reserved=false;
        try {
            Response cached=leader ? cached(user,cache,key,exact,persistent) : null;
            if(leader && cached==null){
                acquired=slots.tryAcquire();if(!acquired)throw new ApiProblem(429,"TRANSLATION_BUSY","翻译服务繁忙，请稍后重试",2);
            }
            boolean charge=leader && cached==null;
            try {
                tx.executeWithoutResult(status -> {
                    Instant now=clock.instant();db.insertReceipt(bytes(user),bytes(request),requestHash,cache,now,now.plusSeconds(86400));
                    if(charge)rates.reserveTranslation(user,exact.codePointCount(0,exact.length()),config.getPerUserHour(),config.getPerUserDayChars(),config.getGlobalDayChars());
                });reserved=true;
            } catch(DuplicateKeyException duplicate){return replay(user,db.receipt(bytes(user),bytes(request)),requestHash,key,exact,persistent);}
            Response result;
            if(!leader){
                try{result=existing.get(config.getTotalTimeoutMs()+1000L,TimeUnit.MILLISECONDS);}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw unknown();}
                catch(TimeoutException e){throw unknown();}
                catch(ExecutionException e){if(e.getCause() instanceof ApiProblem p)throw p;throw unknown();}
            } else if(cached!=null)result=cached;
            else {
                long started=System.nanoTime();
                var output = explanation
                        ? provider.explainWord(exact, body.wordSource().wordStart(), body.wordSource().wordEnd())
                        : provider.translate(exact);
                Instant now=clock.instant();
                org.slf4j.LoggerFactory.getLogger(TranslationService.class).info("translation request={} providerMs={} inputTokens={} outputTokens={}",request,(System.nanoTime()-started)/1000000,output.inputTokens(),output.outputTokens());
                UUID id=persistent?UUID.randomUUID():null;
                if(id!=null){
                    UUID insertedId=id;
                    tx.executeWithoutResult(status -> db.saveCache(bytes(insertedId),bytes(user),cache,exact,output.text(),now,now.plusSeconds(86400L*config.getCacheTtlDays())));
                    var saved=db.cache(bytes(user),cache,now);if(saved==null)throw unknown();idValueCheck(saved,exact);id=id(saved,"id");
                }
                result=new Response(id,exact,output.text(),"qwen",output.model(),"en","zh-CN",now,false);
            }
            // A client must never see success before the durable terminal receipt commits.
            final Response completed=result;
            tx.executeWithoutResult(status -> {if(db.complete(bytes(user),bytes(request),"SUCCESS",completed.translationId()==null?null:bytes(completed.translationId()),null,clock.instant())!=1)throw unknown();});
            remember(key,result);
            if(leader)flight.complete(result);
            return result;
        } catch(RuntimeException error){
            ApiProblem problem=error instanceof ApiProblem p?p:unknown();
            if(reserved){try{String state=problem.status()==504 || problem.code().equals("TRANSLATION_RESULT_UNKNOWN") || problem.code().equals("TRANSLATION_UPSTREAM_UNAVAILABLE")?"UNKNOWN":"FAILED";
                tx.executeWithoutResult(status -> db.complete(bytes(user),bytes(request),state,null,problem.code(),clock.instant()));
            }catch(RuntimeException ignored){/* stale IN_PROGRESS is interpreted as UNKNOWN; never re-send */}}
            if(leader)flight.completeExceptionally(problem);throw problem;
        } finally {if(acquired)slots.release();if(leader)flights.remove(key,flight);}
    }
    private Response replay(UUID user,Map<String,Object> r,byte[] hash,String key,String exact,boolean persistent){
        if(r==null)throw unknown();
        if(!MessageDigest.isEqual(hash,(byte[])r.get("request_hash")))throw new ApiProblem(409,"IDEMPOTENCY_KEY_REUSED","请求编号已用于其他翻译");
        if(!time(r,"expires_at").isAfter(clock.instant()))throw expired();
        switch(text(r,"state")){
            case "SUCCESS": {
                Response value=null;
                if(persistent && r.get("translation_id")!=null){var row=db.byId(bytes(user),r.get("translation_id"),clock.instant());if(row!=null)value=fromRow(row,exact);}
                else if(!persistent)value=remembered(key);
                if(value==null)throw expired();return hit(value);
            }
            case "FAILED": {String code=text(r,"error_code");throw new ApiProblem(code.equals("TRANSLATION_INVALID_RESPONSE")?502:503,code,"上次翻译未完成，可主动重新翻译");}
            case "IN_PROGRESS": {if(time(r,"updated_at").plusSeconds(30).isAfter(clock.instant()))throw new ApiProblem(409,"TRANSLATION_IN_PROGRESS","翻译处理中，可稍后查询结果",1);throw unknown();}
            default:throw unknown();
        }
    }
    private Response cached(UUID user,byte[] cache,String key,String exact,boolean persistent){
        if(persistent){var row=db.cache(bytes(user),cache,clock.instant());return row==null?null:fromRow(row,exact);}
        var value=remembered(key);return value==null?null:hit(value);
    }
    private void idValueCheck(Map<String,Object> row,String exact){
        if(!exact.equals(text(row,"source_text")) || !"qwen".equals(text(row,"provider")) || !"qwen-mt-flash".equals(text(row,"model"))
            || !"m07-v1".equals(text(row,"policy_version")) || !"en".equals(text(row,"source_lang")) || !"zh-CN".equals(text(row,"target_lang")))throw unknown();
    }
    private Response fromRow(Map<String,Object> row,String exact){idValueCheck(row,exact);return new Response(id(row,"id"),exact,text(row,"translated_text"),"qwen","qwen-mt-flash","en","zh-CN",time(row,"translated_at"),true);}
    private static Response hit(Response v){return new Response(v.translationId(),v.sourceText(),v.text(),v.provider(),v.model(),v.sourceLang(),v.targetLang(),v.translatedAt(),true);}
    private synchronized Response remembered(String key){var value=memory.get(key);if(value==null)return null;if(!value.expiry().isAfter(clock.instant())){memory.remove(key);return null;}return value.value();}
    private synchronized void remember(String key,Response v){memory.put(key,new Memory(v,clock.instant().plusSeconds(300)));while(memory.size()>256)memory.remove(memory.keySet().iterator().next());}
    public Map<String,Object> snapshot(UUID user,UUID translation,String exact){
        if(!config.isPersistResults() || translation==null)return null;
        var row=db.byId(bytes(user),bytes(translation),clock.instant());if(row==null)return null;
        try{idValueCheck(row,exact);return row;}catch(ApiProblem invalid){return null;}
    }
    @Scheduled(fixedDelay=60000) public void cleanup(){if(!config.isEnabled())return;db.cleanupRequests(clock.instant());db.cleanupCache(clock.instant());synchronized(this){memory.values().removeIf(v -> !v.expiry().isAfter(clock.instant()));}}
    private static byte[] hash(String v){try{return MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8));}catch(Exception e){throw new IllegalStateException(e);}}
    private static ApiProblem unknown(){return new ApiProblem(409,"TRANSLATION_RESULT_UNKNOWN","上次结果未确认，重新翻译可能再次计费");}
    private static ApiProblem expired(){return new ApiProblem(409,"TRANSLATION_RESULT_EXPIRED","上次翻译结果已过期，重新翻译可能再次计费");}
}
