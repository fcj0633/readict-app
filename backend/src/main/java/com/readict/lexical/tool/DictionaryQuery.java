package com.readict.lexical.tool;

import static com.readict.lexical.core.DictionaryJson.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.sql.Connection;
import java.util.*;
import javax.sql.DataSource;
import com.readict.lexical.core.*;
import com.readict.lexical.infrastructure.persistence.mapper.DictionaryMapper;
import com.readict.shared.config.DatabaseEnvironmentGuard;
import com.readict.shared.persistence.typehandler.UuidBinaryTypeHandler;
import org.springframework.boot.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Emits identity/count/hash evidence only. MySQL enforces READ ONLY transactions. */
public final class DictionaryQuery {
    private DictionaryQuery() {}
    static List<String> words(Path file) throws Exception {
        check(Files.size(file)<=128*1024,"WORDS_BYTES_BUDGET");
        String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(Files.readAllBytes(file))).toString();
        check(!text.startsWith("\ufeff"),"WORDS_BOM");
        var result=new ArrayList<String>();
        for(String s:text.split("\\r?\\n",-1)) if(!s.isBlank()) {
            check(s.length()<=128&&s.equals(s.strip())&&s.codePoints().noneMatch(c->Character.getType(c)==Character.CONTROL||Character.getType(c)==Character.FORMAT),"WORDS_INVALID");result.add(s);
        }
        check(!result.isEmpty()&&result.size()<=1000,"WORDS_INVALID");return result;
    }
    static int run(String[] args) {
        try {
            String file=null,profile=null;
            for(int i=1;i<args.length;i++) {
                if(args[i].equals("--words-file")&&file==null&&i+1<args.length)file=args[++i];
                else if(args[i].startsWith("--spring.profiles.active=")&&profile==null)profile=args[i].substring(args[i].indexOf('=')+1);
                else throw new IllegalArgumentException();
            }
            check(file!=null&&Set.of("dev","test").contains(profile==null?"":profile),"USAGE_INVALID");var words=words(Path.of(file));
            var app=new SpringApplication(DictionaryQueryConfiguration.class);app.setWebApplicationType(WebApplicationType.NONE);app.setBannerMode(Banner.Mode.OFF);app.addInitializers(new DatabaseEnvironmentGuard());
            try(var context=app.run("--spring.profiles.active="+profile,"--spring.main.web-application-type=none","--mybatis-plus.mapper-locations=classpath*:/mapper/lexical/*.xml","--spring.datasource.hikari.read-only=true")) {
                var ds=context.getBean(DataSource.class);var jdbc=context.getBean(JdbcTemplate.class);
                try(var c=ds.getConnection()) {check(c.getCatalog().equals("readict_"+profile)&&c.getMetaData().getUserName().startsWith("readict_"+profile+"_app@"),"DATABASE_IDENTITY_INVALID");}
                check(Arrays.stream(context.getBeanDefinitionNames()).noneMatch(n->n.toLowerCase(Locale.ROOT).contains("flyway")||n.equals("dictionaryImporter")||n.equals("springSessionRepositoryFilter")),"QUERY_GRAPH_UNSAFE");
                // Connector/J propagates setReadOnly to MySQL's session transaction mode.
                // Do not execute Spring's additional SET TRANSACTION via executeUpdate:
                // the driver rejects it on an already read-only connection (S1009).
                var manager=new DataSourceTransactionManager(ds);
                var tx=new TransactionTemplate(manager);tx.setReadOnly(true);tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
                var db=context.getBean(DictionaryMapper.class);var provider=context.getBean(LocalDictionaryProvider.class);
                var result=new LinkedHashMap<String,Object>();result.put("schema","readict-dictionary-query-1");result.put("profile",profile);result.put("before",active(jdbc));
                result.put("snapshot",tx.execute(status->{
                    var report=new LinkedHashMap<String,Object>();
                    int readOnly=jdbc.queryForObject("SELECT @@transaction_read_only",Integer.class);check(readOnly==1,"QUERY_TRANSACTION_NOT_READ_ONLY");report.put("transactionReadOnly",readOnly);report.put("active",active(jdbc));
                    report.put("migrationFingerprint",hash(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank")));
                    var queries=new ArrayList<Object>();
                    for(String word:words){
                        var r=provider.lookup(word,null);var q=new LinkedHashMap<String,Object>();q.put("word",word);q.put("status",r.status());q.put("queryKey",r.queryKey());q.put("dataset",r.dataset());q.put("resolvedLemmaKey",r.resolvedLemmaKey());q.put("regionCount",r.regions().size());q.put("resultHash",hash(r));
                        var legacyRegions=r.regions().deepCopy();for(var region:legacyRegions)((tools.jackson.databind.node.ObjectNode)region).remove("sourceOrdinal");
                        q.put("legacyR4Hash",hash(new DictionaryProvider.LookupResult(r.status(),r.queryKey(),r.dataset(),r.resolvedLemmaKey(),legacyRegions)));
                        int senses=0;var ids=new ArrayList<String>();var lemmas=new LinkedHashSet<String>();
                        for(var region:r.regions()){senses+=region.path("senses").size();ids.add(region.path("entryId").asString());lemmas.add(region.path("lemmaKey").asString());}
                        q.put("senseCount",senses);q.put("entryIds",ids);q.put("lemmaKeys",lemmas);
                        if(r.dataset()!=null&&r.queryKey()!=null){byte[] id=UuidBinaryTypeHandler.encode(UUID.fromString(r.dataset().datasetId()));
                            q.put("sqlEntryCount",db.findEntries(id,r.queryKey()).size());
                            q.put("directLemmaRows",jdbc.queryForObject("SELECT COUNT(*) FROM dictionary_entry WHERE dataset_id=? AND lemma_key=?",Long.class,id,r.queryKey()));
                            q.put("formRows",jdbc.queryForObject("SELECT COUNT(*) FROM dictionary_form_mapping WHERE dataset_id=? AND surface_key=?",Long.class,id,r.queryKey()));
                        }queries.add(q);
                    }
                    report.put("queries",queries);return report;
                }));
                result.put("after",active(jdbc));result.put("activeUnchanged",json(result.get("before")).equals(json(result.get("after"))));System.out.println("QUERY_RESULT="+json(result));
                check(Boolean.TRUE.equals(result.get("activeUnchanged")),"ACTIVE_CHANGED_DURING_QUERY");return 0;
            }
        }catch(DictionaryFailure e){System.err.println(json(Map.of("code",e.code)));return 4;}
        catch(Exception e){Throwable root=e;while(root.getCause()!=null)root=root.getCause();var error=new LinkedHashMap<String,Object>();error.put("code","QUERY_FAILED");error.put("type",e.getClass().getSimpleName());error.put("causeType",root.getClass().getSimpleName());if(root instanceof java.sql.SQLException sql){error.put("sqlState",String.valueOf(sql.getSQLState()));error.put("vendorCode",sql.getErrorCode());}System.err.println(json(error));return 4;}
    }
    private static Map<String,Object> active(JdbcTemplate jdbc) {
        var row=jdbc.queryForMap("SELECT a.version,LOWER(HEX(a.dataset_id)) datasetHex,d.status,CAST(d.manifest_json AS CHAR CHARACTER SET utf8mb4) manifest FROM dictionary_active a LEFT JOIN dictionary_dataset d ON d.id=a.dataset_id WHERE a.slot=1");
        var result=new LinkedHashMap<String,Object>();result.put("version",row.get("version"));result.put("datasetHex",row.get("datasetHex"));result.put("status",row.get("status"));
        if(row.get("manifest")!=null){var m=parse(row.get("manifest").toString());result.put("manifest",m);byte[] id=HexFormat.of().parseHex(row.get("datasetHex").toString());
            result.put("entries",jdbc.queryForObject("SELECT COUNT(*) FROM dictionary_entry WHERE dataset_id=?",Long.class,id));result.put("senses",jdbc.queryForObject("SELECT COUNT(*) FROM dictionary_sense WHERE dataset_id=?",Long.class,id));result.put("forms",jdbc.queryForObject("SELECT COUNT(*) FROM dictionary_form_mapping WHERE dataset_id=?",Long.class,id));
        }return result;
    }
}
