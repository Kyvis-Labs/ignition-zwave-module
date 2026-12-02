package com.kyvislabs.zwave.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kyvislabs.zwave.client.event.EventParser;
import com.kyvislabs.zwave.client.event.ZWaveEvent;
import com.kyvislabs.zwave.client.model.NodeStatus;
import com.kyvislabs.zwave.client.model.ZWaveNetwork;
import com.kyvislabs.zwave.client.model.ZWaveNode;
import org.junit.jupiter.api.Test;

/** Replays events captured from the live server (fixtures/events.jsonl) against the captured state. */
class EventReplayTest {

    static List<JsonObject> events() throws Exception {
        List<JsonObject> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                EventReplayTest.class.getResourceAsStream("/fixtures/events.jsonl"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.isBlank()) {
                    out.add(JsonParser.parseString(line).getAsJsonObject().getAsJsonObject("event"));
                }
            }
        }
        return out;
    }

    @Test
    void everyCapturedEventIsTypedAndApplies() throws Exception {
        ZWaveNetwork net = ModelTest.network();
        List<JsonObject> raw = events();
        assertFalse(raw.isEmpty());
        int wakeUps = 0;
        for (JsonObject ev : raw) {
            ZWaveEvent e = EventParser.parse(ev, (nodeId, id) -> net.node(nodeId).flatMap(n -> n.value(id)).orElse(null));
            assertFalse(e instanceof ZWaveEvent.Other, "untyped: " + ev);
            ZWaveClient.apply(net, e);
            if (e instanceof ZWaveEvent.ValueChanged vc) {
                ZWaveNode n = net.node(vc.nodeId()).orElseThrow();
                assertEquals(vc.value().value(), n.value(vc.value().id()).orElseThrow().value());
                assertNotNull(vc.value().commandClassName());
                assertFalse(vc.value().metadata().raw().size() == 0, "metadata kept for " + vc.value().id());
            }
            if (e instanceof ZWaveEvent.NodeStatusChanged sc && sc.status() == NodeStatus.AWAKE) {
                wakeUps++;
            }
            if (e instanceof ZWaveEvent.NodeStatistics ns && ns.lastSeen() != null) {
                assertTrue(!net.node(ns.nodeId()).orElseThrow().lastSeen().isBefore(ns.lastSeen()));
            }
        }
        assertTrue(wakeUps > 0, "fixture should include a wake-up");
    }
}
