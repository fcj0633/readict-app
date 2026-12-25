package com.readict.review.api;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import com.readict.review.application.ReviewCommand;
import com.readict.review.application.ReviewCommand.Action;
import com.readict.review.application.ReviewCommand.Operation;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.shared.web.ApiProblem;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

record ReviewRequest(ReviewCommand command, UUID scanToken) {
    private static final Pattern UUID_FORMAT = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern VERSION = Pattern.compile("0|[1-9][0-9]{0,18}");
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    static ReviewRequest decode(String requestId, Operation operation, UUID target, String content) {
        try {
            var node = JSON.readTree(content);
            if (node == null || !node.isObject()) throw invalid();
            Set<String> fields = switch (operation) {
                case PUT_PREFERENCES -> Set.of("expectedUserVersion", "autoAudio", "zoneId");
                case START -> Set.of("expectedUserVersion", "kind", "scanToken", "sourceKeys", "replaceGroupId");
                case RESUME, PAUSE, RETRY, SELECT -> Set.of("expectedGroupRevision");
                case PUBLISH -> Set.of("slotRevision");
                case REVEAL -> Set.of("slotRevision", "attemptRevision", "action", "optionId");
                case CORRECT, REOPEN, SUBMIT -> Set.of("slotRevision", "attemptRevision", "answerRevision");
            };
            Map<String, Object> values = new HashMap<>();
            UUID scan = null;
            for (var entry : node.properties()) {
                var key = entry.getKey();
                var value = entry.getValue();
                if (!fields.contains(key)) throw invalid();
                if ("scanToken".equals(key)) scan = value.isNull() ? null : uuid(string(value));
                else values.put(key, decodeField(key, value));
            }
            for (String field : fields) {
                if (!node.has(field) && !Set.of("zoneId", "optionId", "scanToken", "sourceKeys", "replaceGroupId").contains(field)) throw invalid();
            }
            return new ReviewRequest(new ReviewCommand(uuid(requestId), operation, target, values), scan);
        } catch (JacksonException | IllegalArgumentException malformed) {
            throw invalid();
        }
    }

    private static Object decodeField(String key, JsonNode value) {
        return switch (key) {
            case "kind" -> Kind.valueOf(string(value));
            case "action" -> Action.valueOf(string(value));
            case "sourceKeys" -> string(value);
            case "replaceGroupId" -> uuid(string(value));
            case "zoneId" -> value.isNull() ? null : string(value);
            case "optionId" -> value.isNull() ? null : uuid(string(value));
            case "autoAudio" -> {
                if (!value.isBoolean()) throw invalid();
                yield value.asBoolean();
            }
            default -> {
                String text = string(value);
                if (!VERSION.matcher(text).matches()) throw invalid();
                yield Long.parseLong(text);
            }
        };
    }

    static UUID uuid(String value) {
        if (value == null || !UUID_FORMAT.matcher(value).matches()) throw invalid();
        return UUID.fromString(value);
    }

    private static String string(JsonNode value) {
        if (!value.isString()) throw invalid();
        return value.asText();
    }

    private static ApiProblem invalid() {
        return new ApiProblem(400, "INVALID_REQUEST", "复习请求参数有误");
    }
}
