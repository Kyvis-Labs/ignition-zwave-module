package com.kyvislabs.zwave.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

/** Checks the Phase 0 fixtures captured from the live server parse and hold what the plan relies on. */
public class FixtureTest {

    public static JsonObject load(String name) throws Exception {
        try (Reader r = new InputStreamReader(
                FixtureTest.class.getResourceAsStream("/fixtures/" + name), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(r).getAsJsonObject();
        }
    }

    static Stream<JsonElement> stream(com.google.gson.JsonArray a) {
        return StreamSupport.stream(a.spliterator(), false);
    }

    @Test
    void versionMessage() throws Exception {
        JsonObject v = load("version.json");
        assertEquals("version", v.get("type").getAsString());
        assertEquals(3735928559L, v.get("homeId").getAsLong());
        assertTrue(v.get("maxSchemaVersion").getAsInt() >= 44);
    }

    @Test
    void stateHasNodesWithLastSeenAndUntimestampedValues() throws Exception {
        JsonObject state = load("start_listening.json").getAsJsonObject("result").getAsJsonObject("state");
        var nodes = state.getAsJsonArray("nodes");
        assertEquals(17, nodes.size());
        for (JsonElement e : nodes) {
            JsonObject n = e.getAsJsonObject();
            assertTrue(n.has("status"), "status on node " + n.get("nodeId"));
            for (JsonElement ve : n.getAsJsonArray("values")) {
                JsonObject v = ve.getAsJsonObject();
                // Values carry no timestamp; node.get_value_timestamp is needed for real times.
                assertFalse(v.has("timestamp") || v.has("lastUpdate"));
                assertTrue(v.has("commandClass") && v.has("endpoint") && v.has("property"));
            }
        }
        JsonObject leak = stream(nodes).map(JsonElement::getAsJsonObject)
                .filter(n -> n.get("nodeId").getAsInt() == 22).findFirst().orElseThrow();
        assertNotNull(leak.get("lastSeen"));
    }

    @Test
    void propertyKeysAreNotAlwaysStrings() throws Exception {
        JsonObject state = load("start_listening.json").getAsJsonObject("result").getAsJsonObject("state");
        boolean numericKey = stream(state.getAsJsonArray("nodes"))
                .flatMap(n -> stream(n.getAsJsonObject().getAsJsonArray("values")))
                .map(JsonElement::getAsJsonObject)
                .anyMatch(v -> v.has("propertyKey") && v.get("propertyKey").isJsonPrimitive()
                        && v.get("propertyKey").getAsJsonPrimitive().isNumber());
        assertTrue(numericKey, "expected at least one numeric propertyKey (e.g. Configuration bitmasks)");
    }

    @Test
    void timestampAndErrorShapes() throws Exception {
        assertTrue(load("get_value_timestamp.json").getAsJsonObject("result").get("timestamp").getAsLong() > 0);
        JsonObject err = load("error_node_not_found.json");
        assertFalse(err.get("success").getAsBoolean());
        assertEquals("node_not_found", err.get("errorCode").getAsString());
    }

    @Test
    void realSetValueReply() throws Exception {
        // ZEN51 light switch turned off on a test network, with the owner's approval.
        JsonObject capture = load("set_value_zen51_off.json");
        JsonObject result = capture.getAsJsonObject("reply").getAsJsonObject("result");
        var r = com.kyvislabs.zwave.client.model.SetValueResult.fromCommandResult(result);
        assertEquals(com.kyvislabs.zwave.client.model.SetValueResult.Status.SUCCESS, r.status());
        assertTrue(r.accepted());
        assertTrue(capture.getAsJsonArray("events").size() > 0, "value updated events follow the reply");
    }
}
