package com.kyvislabs.zwave.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.kyvislabs.zwave.client.model.NodeHealth;
import com.kyvislabs.zwave.client.model.NodeStatus;
import com.kyvislabs.zwave.client.model.ServerVersion;
import com.kyvislabs.zwave.client.model.ValueId;
import com.kyvislabs.zwave.client.model.ZWaveNetwork;
import com.kyvislabs.zwave.client.model.ZWaveNode;
import org.junit.jupiter.api.Test;

class ModelTest {

    static ZWaveNetwork network() throws Exception {
        JsonObject state = FixtureTest.load("start_listening.json").getAsJsonObject("result").getAsJsonObject("state");
        return new ZWaveNetwork(ServerVersion.fromJson(FixtureTest.load("version.json")), 44, state);
    }

    @Test
    void numericValueIdsMatchAcrossParsedAndBuilt() throws Exception {
        ValueId parsed = ValueId.fromJson(JsonParser.parseString(
                "{\"commandClass\":112,\"endpoint\":0,\"property\":65,\"propertyKey\":1}").getAsJsonObject());
        ValueId built = new ValueId(112, 0, new JsonPrimitive(65), new JsonPrimitive(1));
        assertEquals(built, parsed);
        assertEquals(built.hashCode(), parsed.hashCode());
        assertTrue(network().node(27).orElseThrow().value(built).isPresent(), "Configuration param 65/1 on node 27");
        assertEquals("112-0-65-1", built.toString());
    }

    @Test
    void everyValueInTheFixtureParses() throws Exception {
        ZWaveNetwork net = network();
        int total = net.nodes().stream().mapToInt(n -> n.values().size()).sum();
        assertTrue(total > 400, "values: " + total);
        assertEquals(0, net.node(1).orElseThrow().values().size());
        assertTrue(net.node(1).orElseThrow().controllerNode());
    }

    @Test
    void overdueRule() throws Exception {
        ZWaveNode n22 = network().node(22).orElseThrow(); // 6 h wake-up interval
        Instant seen = n22.lastSeen();
        Duration margin = Duration.ofHours(1);
        Duration fallback = Duration.ofHours(24);
        assertEquals(Duration.ofHours(13), NodeHealth.allowedSilence(n22, margin, fallback));
        assertFalse(NodeHealth.isOverdue(n22, seen.plus(Duration.ofHours(12)), margin, fallback));
        assertTrue(NodeHealth.isOverdue(n22, seen.plus(Duration.ofHours(14)), margin, fallback));

        ZWaveNode zen51 = network().node(20).orElseThrow(); // mains
        assertFalse(zen51.isSleepingNode());
        assertFalse(NodeHealth.isOverdue(zen51, Instant.now().plus(Duration.ofDays(30)), margin, fallback));
        zen51.setStatus(NodeStatus.DEAD);
        assertTrue(NodeHealth.isOverdue(zen51, Instant.now(), margin, fallback));
    }

    @Test
    void seenNeverMovesBackwards() {
        ZWaveNode n = new ZWaveNode(9);
        n.seen(Instant.parse("2026-01-02T00:00:00Z"));
        n.seen(Instant.parse("2026-01-01T00:00:00Z"));
        assertEquals(Instant.parse("2026-01-02T00:00:00Z"), n.lastSeen());
    }
}
