package com.readict.lexical.tool;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DictionaryQueryTest {
    @TempDir Path temp;
    @Test void wordsAreBoundedStrictAndPreserveDuplicates() throws Exception {
        Path file=temp.resolve("words.txt");Files.writeString(file,"read\ncan't\nread\n");
        assertEquals(java.util.List.of("read","can't","read"),DictionaryQuery.words(file));
        Files.write(file,new byte[]{(byte)255});assertThrows(Exception.class,()->DictionaryQuery.words(file));
        for(String invalid:java.util.List.of("\ufeffread"," read","x".repeat(129),"x\n".repeat(1001),"\n")) {
            Files.writeString(file,invalid,StandardCharsets.UTF_8);assertThrows(Exception.class,()->DictionaryQuery.words(file));
        }
    }
    @Test void invalidArgumentsCannotStartDatabase() {
        assertEquals(4,DictionaryQuery.run(new String[]{"query","--spring.profiles.active=prod"}));
        assertEquals(4,DictionaryQuery.run(new String[]{"query","--dataset","x"}));
    }
    @Test void queryConfigurationNeverImportsMigrationOrImporter() {
        var config=DictionaryQueryConfiguration.class.getAnnotation(org.springframework.boot.autoconfigure.ImportAutoConfiguration.class);
        assertTrue(java.util.Arrays.stream(config.value()).noneMatch(c->c.getName().contains("Flyway")));
        var imports=DictionaryQueryConfiguration.class.getAnnotation(org.springframework.context.annotation.Import.class);
        assertArrayEquals(new Class<?>[]{com.readict.lexical.core.LocalDictionaryProvider.class},imports.value());
    }
}
