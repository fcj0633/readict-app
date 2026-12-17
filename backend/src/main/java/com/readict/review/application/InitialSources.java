package com.readict.review.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import com.readict.shared.web.ApiProblem;

/** Empty means all favorites. A scoped selection is a canonical set of account-specific source digests. */
public final class InitialSources {
    private InitialSources() {}

    public static String canonical(String raw) {
        if (raw.isEmpty()) return "";
        if (raw.length() > 4159 || !raw.matches("[0-9a-f]{64}(,[0-9a-f]{64}){0,63}")) {
            throw new ApiProblem(400, "INVALID_REQUEST", "请选择有效的新词来源，最多可选 64 本");
        }
        return Arrays.stream(raw.split(",")).distinct().sorted().collect(Collectors.joining(","));
    }

    // Same UTF-8 input as ReviewMapper.sourceDigest. Titles never enter historical group data.
    static String key(UUID user, String title) {
        try {
            var input = user.toString().replace("-", "") + title;
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static List<String> keys(String value) {
        return value.isEmpty() ? List.of() : List.of(value.split(","));
    }
}
