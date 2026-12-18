package br.com.yuriserrano.linkpulse.analytics.messaging;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.UUID;

import br.com.yuriserrano.linkpulse.analytics.domain.RedirectRequestEvent;
import br.com.yuriserrano.linkpulse.analytics.domain.ShortCode;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static br.com.yuriserrano.linkpulse.analytics.domain.RedirectRequestEvent.EventType.REDIRECT_REQUESTED;

final class RedirectDecoder {

    static final String ROUTING_KEY = "redirect.requested.v1";

    private final JsonMapper json = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    RedirectRequestEvent decode(String key, byte[] body) {
        if (!ROUTING_KEY.equals(key)) {
            throw new IllegalArgumentException("unsupported-version");
        }
        if (body.length > 4096) {
            throw new IllegalArgumentException("oversized");
        }
        JsonNode root;
        try {
            root = json.readTree(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString());
        } catch (JacksonException | CharacterCodingException ex) {
            throw new IllegalArgumentException("malformed-json");
        }
        try {
            String id = field(root, "eventId");
            UUID uuid = UUID.fromString(id);
            String timestamp = field(root, "occurredAt");
            if (!uuid.toString().equalsIgnoreCase(id) || !REDIRECT_REQUESTED.name().equals(field(root, "eventType"))
                    || !timestamp.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?Z")) {
                throw new IllegalArgumentException();
            }
            return new RedirectRequestEvent(uuid, new ShortCode(field(root, "code")), REDIRECT_REQUESTED,
                    OffsetDateTime.parse(timestamp).toInstant());
        } catch (IllegalArgumentException | DateTimeParseException ex) {
            throw new IllegalArgumentException("invalid-fields");
        }
    }

    private String field(JsonNode root, String name) {
        if (root == null || !root.path(name).isString()) {
            throw new IllegalArgumentException();
        }
        return root.get(name).asString();
    }
}
