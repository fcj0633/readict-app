package com.readict.translation.infrastructure.persistence;
import java.util.*;
import org.springframework.stereotype.Repository;
import com.readict.translation.infrastructure.persistence.mapper.TranslationMapper;
@Repository
public class TranslationRepository {
 private final TranslationMapper mapper;
 public TranslationRepository(TranslationMapper m){mapper=m;}
 public Map<String,Object> receipt(Object... a){return mapper.receipt(a);}
 public Map<String,Object> cache(Object... a){return mapper.cache(a);}
 public Map<String,Object> byId(Object... a){return mapper.byId(a);}
 public int insertReceipt(Object... a){return mapper.insertReceipt(a);}
 public int complete(Object... a){return mapper.complete(a);}
 public int saveCache(Object... a){return mapper.saveCache(a);}
 public int cleanupRequests(Object... a){return mapper.cleanupRequests(a);}
 public int cleanupCache(Object... a){return mapper.cleanupCache(a);}
}
