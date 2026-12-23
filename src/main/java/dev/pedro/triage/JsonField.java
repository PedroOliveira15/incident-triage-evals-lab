package dev.pedro.triage;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

final class JsonField {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private JsonField() {}

    static String read(String json, String field) {
        var root = JSON.readTree(json);
        if (!root.isObject() || root.size() != 1 || !root.path(field).isString()) {
            throw new IllegalArgumentException("Expected one string field.");
        }
        return root.get(field).asString();
    }
}
