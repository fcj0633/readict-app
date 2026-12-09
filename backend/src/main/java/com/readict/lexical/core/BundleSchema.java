package com.readict.lexical.core;

import static com.readict.lexical.core.DictionaryJson.*;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** Evaluates the bounded subset used by the checked-in, closed bundle schema. */
final class BundleSchema {
    private final JsonNode schema;
    BundleSchema(JsonNode schema){this.schema=schema;}
    void validate(String definition,JsonNode value){check(matches(schema.path("$defs").path(definition),value),"OALD_SCHEMA:"+definition);}
    private boolean matches(JsonNode rule,JsonNode value){
        if(rule.has("$ref")){String ref=rule.path("$ref").asText();check(ref.startsWith("#/$defs/"),"OALD_SCHEMA_RESOURCE");return matches(schema.path("$defs").path(ref.substring(8)),value);}
        for(String op:List.of("anyOf","oneOf"))if(rule.has(op)){int n=0;for(var candidate:rule.path(op))if(matches(candidate,value))n++;if(op.equals("anyOf")?n==0:n!=1)return false;}
        if(rule.has("const")&&!rule.path("const").equals(value))return false;
        if(rule.has("enum")){boolean found=false;for(var option:rule.path("enum"))if(option.equals(value))found=true;if(!found)return false;}
        if(rule.has("type")){boolean valid=false;var types=rule.path("type");if(types.isArray()){for(var type:types)valid|=type(type.asText(),value);}else valid=type(types.asText(),value);if(!valid)return false;}
        if(value.isString()){
            String text=value.asText();int length=text.codePointCount(0,text.length());if(rule.has("minLength")&&length<rule.path("minLength").asInt()||rule.has("maxLength")&&length>rule.path("maxLength").asInt())return false;
            if(rule.has("pattern")&&!java.util.regex.Pattern.compile(rule.path("pattern").asText()).matcher(text).find())return false;
        }
        if(value.isNumber())if(!value.isIntegralNumber()||!value.canConvertToLong()||rule.has("minimum")&&value.asLong()<rule.path("minimum").asLong()||rule.has("maximum")&&value.asLong()>rule.path("maximum").asLong())return false;
        if(value.isObject()){
            for(var name:rule.path("required"))if(!value.has(name.asText()))return false;
            for(String key:value.propertyNames()){
                if(rule.path("properties").has(key)){if(!matches(rule.path("properties").path(key),value.path(key)))return false;}
                else if(rule.has("additionalProperties")){var extra=rule.path("additionalProperties");if(extra.isBoolean()&&!extra.asBoolean())return false;if(extra.isObject()&&!matches(extra,value.path(key)))return false;}
            }
        }
        if(value.isArray()){
            if(rule.has("minItems")&&value.size()<rule.path("minItems").asInt()||rule.has("maxItems")&&value.size()>rule.path("maxItems").asInt())return false;
            Set<JsonNode> seen=new HashSet<>();for(var item:value){if(rule.has("items")&&!matches(rule.path("items"),item))return false;if(rule.path("uniqueItems").asBoolean()&&!seen.add(item))return false;}
        }
        return true;
    }
    private boolean type(String type,JsonNode value){return switch(type){case "object"->value.isObject();case "array"->value.isArray();case "string"->value.isString();case "integer"->value.isIntegralNumber()&&value.canConvertToLong();case "boolean"->value.isBoolean();case "null"->value.isNull();default->throw new DictionaryFailure("OALD_SCHEMA_RESOURCE");};}
}
