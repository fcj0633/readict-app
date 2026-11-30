package com.readict.translation.infrastructure.persistence.mapper;
import java.util.*;
import org.apache.ibatis.annotations.Param;
public interface TranslationMapper {
    Map<String,Object> receipt(@Param("a") Object[] a);
    Map<String,Object> cache(@Param("a") Object[] a);
    Map<String,Object> byId(@Param("a") Object[] a);
    int insertReceipt(@Param("a") Object[] a);
    int complete(@Param("a") Object[] a);
    int saveCache(@Param("a") Object[] a);
    int cleanupRequests(@Param("a") Object[] a);
    int cleanupCache(@Param("a") Object[] a);
}
