package com.readict.lexical.core;

import tools.jackson.databind.JsonNode;

/** Shared display and snapshot preference; unknown accents are never called British. */
public final class PhoneticSelection {
    private PhoneticSelection() {}
    public static String ipa(JsonNode region) {
        for (String accent : new String[]{"en-GB", "unknown", "en-US"})
            for (JsonNode item : region.path("phonetics"))
                if (accent.equals(item.path("accent").asString()) && !item.path("ipa").asString().isBlank())
                    return item.path("ipa").asString();
        return null;
    }
}
