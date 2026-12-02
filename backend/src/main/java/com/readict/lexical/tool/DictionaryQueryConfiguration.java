package com.readict.lexical.tool;

import com.readict.lexical.core.LocalDictionaryProvider;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.annotation.Import;

/** Query-only graph: no Flyway, importer, component scanning or background jobs. */
@ImportAutoConfiguration({
    org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class,
    org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration.class,
    org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration.class,
    com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration.class
})
@MapperScan("com.readict.lexical.infrastructure.persistence.mapper")
@Import(LocalDictionaryProvider.class)
public class DictionaryQueryConfiguration {}
