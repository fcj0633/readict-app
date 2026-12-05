package com.readict.favorites;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.readict.favorites.application.FavoriteLexicalView;
import com.readict.lexical.core.*;

class FavoriteLexicalViewTest {
    @Test void allTrustedRecordsRetainResponseOrderAndSameChineseDistinctIds() {
        var provider=mock(DictionaryProvider.class);
        var regions=DictionaryJson.parse("[{\"lemmaKey\":\"run\",\"identityConfirmed\":true,\"favoritable\":true,\"sourceOrdinal\":9,\"phonetics\":[{\"accent\":\"en-US\",\"ipa\":\"US\"},{\"accent\":\"unknown\",\"ipa\":\"UNKNOWN\"}],\"senses\":[{\"senseId\":\"b\",\"zh\":\"相同\",\"providerOrder\":8},{\"senseId\":\"a\",\"zh\":\"相同\",\"providerOrder\":0}]},{\"lemmaKey\":\"run\",\"identityConfirmed\":true,\"favoritable\":true,\"sourceOrdinal\":1,\"senses\":[{\"senseId\":\"b\",\"zh\":\"重复\"},{\"senseId\":\"c\",\"zh\":\"保留\"}]},{\"lemmaKey\":\"run\",\"identityConfirmed\":false,\"favoritable\":false,\"matchKind\":\"NAVIGATION\",\"senses\":[{\"senseId\":\"nav\",\"zh\":\"导航\"}]}]");
        when(provider.lookup("run",null)).thenReturn(new DictionaryProvider.LookupResult("FOUND","run",new DictionaryProvider.DatasetRef("d","v","lexical-normalize-v1","local-oald10","p"),"run",regions));
        var view=new FavoriteLexicalView(provider);var row=new HashMap<String,Object>();
        row.put("lemma_key","run");row.put("lemma","run");row.put("normalization_version","lexical-normalize-v1");row.put("dataset_version","v");row.put("entry_key","obsolete");row.put("ipa_snapshot","SAVED");
        assertThat(view.view(row,99).groups()).extracting(g->g.get("senseId")).containsExactly("b","a","c");
        assertThat(view.view(row,2).groups()).hasSize(2);
        assertThat(view.view(row,99).ipa()).isEqualTo("UNKNOWN");
    }
    @Test void unusableCurrentDefinitionsFallBackToUnchangedSavedSnapshot() {
        var provider=mock(DictionaryProvider.class);
        var regions=DictionaryJson.parse("[{\"lemmaKey\":\"run\",\"identityConfirmed\":true,\"favoritable\":true,\"senses\":[{\"senseId\":\"empty\",\"zh\":\" \"}]}]");
        when(provider.lookup("run",null)).thenReturn(new DictionaryProvider.LookupResult("FOUND","run",new DictionaryProvider.DatasetRef("d","v","lexical-normalize-v1","local-oald10","p"),"run",regions));
        var row=new HashMap<String,Object>();row.put("id",DictionaryImporter.bytes("00000000-0000-4000-8000-000000000001"));row.put("lemma","run");row.put("lemma_key","run");row.put("normalization_version","lexical-normalize-v1");row.put("meaning_snapshot","原有快照");row.put("ipa_snapshot","SAVED");
        var view=new FavoriteLexicalView(provider).view(row,99);
        assertThat(view.definitionStatus()).isEqualTo("snapshot");assertThat(view.ipa()).isEqualTo("SAVED");
        assertThat(view.groups()).extracting(g->g.get("zh")).containsExactly("原有快照");
    }
}
