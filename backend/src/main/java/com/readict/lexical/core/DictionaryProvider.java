package com.readict.lexical.core;

import tools.jackson.databind.JsonNode;

public interface DictionaryProvider {
    record DatasetRef(String datasetId,String datasetVersion,String normalizationVersion,String provider,String policyVersion) {}
    record LookupResult(String status,String queryKey,DatasetRef dataset,String resolvedLemmaKey,JsonNode regions,String resultKind) {
        public LookupResult(String status,String queryKey,DatasetRef dataset,String resolvedLemmaKey,JsonNode regions){this(status,queryKey,dataset,resolvedLemmaKey,regions,("FOUND".equals(status)||"AMBIGUOUS".equals(status))?"TRUSTED":regions!=null&&!regions.isEmpty()?"REFERENCE_ONLY":"NONE");}
    }
    LookupResult lookup(String query,String posHint);
}
