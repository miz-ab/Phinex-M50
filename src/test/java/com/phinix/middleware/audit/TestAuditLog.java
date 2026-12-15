package com.phinix.middleware.audit;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public final class TestAuditLog {
    private TestAuditLog() {}
    public static List<JsonNode> message(JsonMapper json, String id) {
        Path file = Path.of("target", "test-logs", "messages.jsonl");
        if (!Files.exists(file)) return List.of();
        try {
            List<JsonNode> result = new ArrayList<>();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                try {
                    var node = json.readTree(line);
                    if (id.equals(node.path("messageId").asString())) result.add(node);
                } catch (RuntimeException unfinishedLine) { /* Concurrent append may be observed mid-line. */ }
            }
            return result;
        } catch (IOException e) { throw new IllegalStateException(e); }
    }
}
