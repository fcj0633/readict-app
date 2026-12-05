package com.readict.lexical.core;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class PhoneticSelectionTest {
    @Test void knownBritishThenUnknownThenAmericanWithoutRelabeling() {
        var region=DictionaryJson.parse("{\"phonetics\":[{\"accent\":\"en-US\",\"ipa\":\"US\"},{\"accent\":\"unknown\",\"ipa\":\"UNKNOWN\"},{\"accent\":\"en-GB\",\"ipa\":\" \"}]}");
        assertEquals("UNKNOWN",PhoneticSelection.ipa(region));
        ((tools.jackson.databind.node.ObjectNode)region.path("phonetics").get(2)).put("ipa","GB");
        assertEquals("GB",PhoneticSelection.ipa(region));
        assertNull(PhoneticSelection.ipa(DictionaryJson.parse("{}")));
    }
}
