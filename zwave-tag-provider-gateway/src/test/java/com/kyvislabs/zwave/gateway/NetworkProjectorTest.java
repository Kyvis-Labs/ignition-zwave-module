package com.kyvislabs.zwave.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.inductiveautomation.ignition.common.tags.model.TagPath;
import com.inductiveautomation.ignition.common.tags.paths.parser.TagPathParser;
import com.kyvislabs.zwave.client.event.EventParser;
import com.kyvislabs.zwave.client.event.ZWaveEvent;
import com.kyvislabs.zwave.client.model.NodeStatus;
import com.kyvislabs.zwave.client.model.ServerVersion;
import com.kyvislabs.zwave.client.model.ZWaveNetwork;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NetworkProjectorTest {

    /** Shortly after the fixtures were captured. */
    static final Instant NOW = Instant.parse("2026-11-28T22:00:00Z");
    static final String LEAK = "Nodes/22/Notification/0/Water Alarm/Sensor status";

    TagStore store;
    NetworkProjector projector;
    ZWaveNetwork net;
    final List<String> changed = new ArrayList<>();
    final List<String> removed = new ArrayList<>();

    static JsonObject load(String name) throws Exception {
        try (var r = new InputStreamReader(NetworkProjectorTest.class.getResourceAsStream("/fixtures/" + name),
                StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(r).getAsJsonObject();
        }
    }

    static ZWaveNetwork network() throws Exception {
        return new ZWaveNetwork(ServerVersion.fromJson(load("version.json")), 44,
                load("start_listening.json").getAsJsonObject("result").getAsJsonObject("state"));
    }

    static NetworkProjector.Options options(boolean config, Set<Integer> nodes) {
        return options(config, nodes, true);
    }

    static NetworkProjector.Options options(boolean config, Set<Integer> nodes, boolean statistics) {
        return new NetworkProjector.Options("ws://test:3000", config, nodes, Duration.ofHours(1),
                Duration.ofHours(24), statistics);
    }

    @BeforeEach
    void setUp() throws Exception {
        build(options(false, Set.of()));
    }

    void build(NetworkProjector.Options o) throws Exception {
        store = new TagStore();
        store.setListener(new TagStore.Listener() {
            @Override
            public void changed(TagStore.Entry entry) {
                changed.add(entry.path);
            }

            @Override
            public void removed(String path) {
                removed.add(path);
            }
        });
        projector = new NetworkProjector(store, o);
        projector.started();
        net = network();
        projector.connected(net, NOW);
    }

    Object value(String path) {
        TagStore.Entry e = store.get(path);
        assertNotNull(e, "no tag " + path);
        return e.value.getValue();
    }

    QualityCode quality(String path) {
        return store.get(path).value.getQuality();
    }

    void event(String json) {
        ZWaveEvent e = EventParser.parse(JsonParser.parseString(json).getAsJsonObject(),
                (n, id) -> net.node(n).flatMap(x -> x.value(id)).orElse(null));
        com.kyvislabs.zwave.client.ZWaveClientAccess.apply(net, e);
        projector.event(e, NOW);
    }

    @Test
    void buildsServerInfoAndValueTags() {
        assertEquals(true, value("Server/Connected"));
        assertEquals("0xdeadbeef", value("Server/HomeId"));
        assertEquals(17, value("Server/NodeCount"));

        assertEquals("utility leak sensor", value("Nodes/22/Info/Name"));
        assertEquals("kitchen", value("Nodes/22/Info/Location"));
        assertEquals("Asleep", value("Nodes/22/Info/Status"));
        assertEquals(21600, value("Nodes/22/Info/WakeUpInterval"));
        assertEquals("Node 5", value("Nodes/5/Info/DisplayName"));

        assertEquals(DataType.Int4, store.get(LEAK).type);
        assertEquals(0, value(LEAK));
        assertEquals(QualityCode.Good, quality(LEAK));
        assertEquals("idle", value(LEAK + "_Label"));
        assertEquals(true, store.get(LEAK).props.get("readOnly"));

        TagStore.Entry temp = store.get("Nodes/22/Multilevel Sensor/0/Air temperature");
        assertNotNull(temp);
        assertEquals(DataType.Float8, temp.type);
        assertEquals("°C", temp.props.get("engUnit"));

        assertEquals(DataType.Float8, store.get("Nodes/22/Battery/0/level").type);
    }

    @Test
    void configurationValuesAreHiddenUnlessAsked() throws Exception {
        assertTrue(store.tagsUnder("Nodes").stream().noneMatch(p -> p.contains("/Configuration/")));
        long without = store.tagCount();
        build(options(true, Set.of()));
        assertTrue(store.tagsUnder("Nodes").stream().anyMatch(p -> p.contains("/Configuration/")));
        System.out.println("tags: " + without + " without Configuration, " + store.tagCount() + " with");
    }

    @Test
    void nodeFilterLimitsTheTree() throws Exception {
        build(options(false, Set.of(22, 30)));
        assertEquals(List.of("22", "30"), store.children("Nodes"));
        assertEquals(2, value("Server/NodeCount"));
    }

    @Test
    void everyPathParsesBackToTheSameComponents() throws Exception {
        build(options(true, Set.of()));
        List<String> all = new ArrayList<>(store.tagsUnder("Nodes"));
        all.addAll(store.tagsUnder("Server"));
        for (String p : all) {
            TagPath parsed = TagPathParser.parse("[ZWave]" + p);
            assertNull(parsed.getProperty(), p);
            assertEquals(p, ZWaveTagProvider.pathOf(parsed), "round trip of " + p);
        }
    }

    @Test
    void valueEventsUpdateTagsAndLabels() {
        changed.clear();
        event("{\"source\":\"node\",\"event\":\"value updated\",\"nodeId\":22,\"args\":{"
                + "\"commandClassName\":\"Notification\",\"commandClass\":113,\"endpoint\":0,"
                + "\"property\":\"Water Alarm\",\"propertyKey\":\"Sensor status\",\"newValue\":2,\"prevValue\":0,"
                + "\"propertyName\":\"Water Alarm\",\"propertyKeyName\":\"Sensor status\"}}");
        assertEquals(2, value(LEAK));
        assertEquals("Water leak detected", value(LEAK + "_Label"));
        assertEquals(Date.from(NOW), store.get(LEAK).value.getTimestamp());
        assertTrue(changed.contains(LEAK));
        assertEquals(1L, value("Server/EventsReceived"));
    }

    @Test
    void deadNodesGoBadStaleButKeepInfoGood() {
        event("{\"source\":\"node\",\"event\":\"dead\",\"nodeId\":20,\"oldStatus\":4}");
        String sw = "Nodes/20/Binary Switch/0/currentValue";
        assertNotNull(store.get(sw));
        assertEquals(QualityCode.Bad_Stale, quality(sw));
        assertEquals("Dead", value("Nodes/20/Info/Status"));
        assertEquals(QualityCode.Good, quality("Nodes/20/Info/Status"));
        assertEquals(true, value("Nodes/20/Info/Overdue"));
        assertEquals(1, value("Server/DeadCount"));

        event("{\"source\":\"node\",\"event\":\"alive\",\"nodeId\":20,\"oldStatus\":3}");
        assertEquals(QualityCode.Good, quality(sw));
        assertEquals(0, value("Server/DeadCount"));
    }

    @Test
    void asleepStaysGood() {
        event("{\"source\":\"node\",\"event\":\"wake up\",\"nodeId\":22,\"oldStatus\":1}");
        event("{\"source\":\"node\",\"event\":\"sleep\",\"nodeId\":22,\"oldStatus\":2}");
        assertEquals("Asleep", value("Nodes/22/Info/Status"));
        assertEquals(QualityCode.Good, quality(LEAK));
    }

    @Test
    void disconnectMarksNodesNotConnectedAndReconnectRestores() throws Exception {
        projector.disconnected("network dropped", NOW);
        assertEquals(false, value("Server/Connected"));
        assertEquals("network dropped", value("Server/LastError"));
        assertEquals(QualityCode.Bad_NotConnected, quality(LEAK));
        assertEquals(QualityCode.Bad_NotConnected, quality("Nodes/22/Info/Status"));
        assertEquals(0, value(LEAK), "last value kept");
        assertEquals(QualityCode.Good, quality("Server/Connected"));

        ZWaveNetwork again = network();
        again.removeNode(5);
        projector.connected(again, NOW.plusSeconds(30));
        assertEquals(QualityCode.Good, quality(LEAK));
        assertEquals(QualityCode.Good, quality("Nodes/22/Info/Status"));
        assertNull(store.get("Nodes/5/Info/Status"), "removed node's tags gone");
        assertFalse(store.children("Nodes").contains("5"));
        assertTrue(removed.contains("Nodes/5/Info/Status"));
    }

    @Test
    void timestampsReplacePlaceholdersOnlyWhenStillCurrent() throws Exception {
        TagStore fresh = new TagStore();
        NetworkProjector p = new NetworkProjector(fresh, options(false, Set.of()));
        p.started();
        List<NetworkProjector.TimestampRequest> reqs = p.connected(network(), NOW);
        assertTrue(reqs.size() > 100, "requests: " + reqs.size());

        var leak = reqs.stream().filter(r -> r.path().equals(LEAK)).findFirst().orElseThrow();
        Instant real = Instant.ofEpochMilli(1764791352700L);
        p.timestamp(leak, real);
        assertEquals(Date.from(real), fresh.get(LEAK).value.getTimestamp());

        var battery = reqs.stream().filter(r -> r.path().equals("Nodes/22/Battery/0/level")).findFirst().orElseThrow();
        p.connected(network(), NOW.plusSeconds(5)); // a reconnect makes old requests stale
        p.timestamp(battery, real);
        assertNotEquals(Date.from(real), fresh.get("Nodes/22/Battery/0/level").value.getTimestamp());
    }

    @Test
    void overdueFlagsTheSilentSensors() {
        assertEquals(true, value("Nodes/27/Info/Overdue"), "battery sensor, ~89 days silent");
        assertEquals(true, value("Nodes/30/Info/Overdue"), "door sensor, ~84 days silent");
        assertEquals(false, value("Nodes/22/Info/Overdue"));
        assertEquals(true, value("Nodes/22/Info/Online"));
        assertEquals(false, value("Nodes/27/Info/Online"));
        assertEquals(false, value("Nodes/20/Info/Overdue"), "mains switch");
        assertEquals(46800L, value("Nodes/22/Info/OverdueAfterSeconds"));
        assertEquals(2, value("Server/OverdueCount"));

        projector.refreshHealth(NOW.plus(Duration.ofHours(14)));
        assertEquals(true, value("Nodes/22/Info/Overdue"), "22 silent past 2×6 h + 1 h");
    }

    @Test
    void statusCodesAreExposed() {
        assertEquals(NodeStatus.ASLEEP.code(), value("Nodes/22/Info/StatusCode"));
        assertEquals("None", value("Nodes/22/Info/SecurityClass"));
    }

    @Test
    void statisticsFromStateAndEvents() throws Exception {
        assertEquals(1081L, value("Server/Statistics/MessagesRX"));
        assertEquals(0L, value("Server/Statistics/NAK"));
        assertEquals(32L, value("Nodes/20/Statistics/CommandsTX"));
        assertEquals(13L, value("Nodes/20/Statistics/CommandsDroppedRX"));
        assertEquals(44.2, value("Nodes/20/Statistics/RTT"));
        assertEquals("via 38, 40k", value("Nodes/20/Statistics/Route"));
        assertEquals("direct, 100k", value("Nodes/22/Statistics/Route"));
        assertNull(value("Nodes/22/Statistics/RSSI"), "not reported yet; the tag exists anyway");
        assertNull(store.get("Nodes/1/Statistics/CommandsTX"), "no statistics for the controller node");

        event("""
                {"source":"node","event":"statistics updated","nodeId":22,
                 "statistics":{"commandsTX":42,"commandsRX":60,"commandsDroppedRX":0,"commandsDroppedTX":0,
                 "timeoutResponse":1,"rtt":38.5,"rssi":-71,"lwr":{"repeaters":[38,20],"protocolDataRate":2},
                 "lastSeen":"2026-11-28T22:10:00Z"}}""");
        assertEquals(42L, value("Nodes/22/Statistics/CommandsTX"));
        assertEquals(-71.0, value("Nodes/22/Statistics/RSSI"));
        assertEquals("via 38 → 20, 40k", value("Nodes/22/Statistics/Route"));
        assertEquals(Date.from(Instant.parse("2026-11-28T22:10:00Z")), value("Nodes/22/Info/LastSeen"));

        event("""
                {"source":"controller","event":"statistics updated",
                 "statistics":{"messagesTX":30,"messagesRX":1100,"messagesDroppedRX":0,"NAK":2,"CAN":0,
                 "timeoutACK":0,"timeoutResponse":0,"timeoutCallback":0,"messagesDroppedTX":0,
                 "backgroundRSSI":{"channel0":{"average":-98,"current":-97},"channel1":{"average":127,"current":127},
                 "timestamp":1764367800000}}}""");
        assertEquals(2L, value("Server/Statistics/NAK"));
        assertEquals(-98.0, value("Server/Statistics/BackgroundRSSI/Channel0"));
        assertNull(value("Server/Statistics/BackgroundRSSI/Channel1"), "127 = not available");

        projector.disconnected("gone", NOW);
        assertEquals(QualityCode.Bad_NotConnected, quality("Server/Statistics/NAK"));
        assertEquals(QualityCode.Bad_NotConnected, quality("Nodes/22/Statistics/RTT"));
        projector.connected(network(), NOW);
        assertEquals(QualityCode.Good, quality("Server/Statistics/NAK"));
        assertEquals(QualityCode.Good, quality("Nodes/22/Statistics/RTT"));
    }

    @Test
    void statisticsCanBeTurnedOff() throws Exception {
        build(options(false, Set.of(), false));
        assertTrue(store.tagsUnder("Nodes").stream().noneMatch(p -> p.contains("/Statistics/")));
        assertTrue(store.tagsUnder("Server/Statistics").isEmpty());
    }

    @Test
    void notificationEventsLandUnderEvents() throws Exception {
        String ev = """
                {"source":"node","event":"notification","nodeId":22,"ccId":113,
                 "endpointIndex":0,"args":{"type":5,"event":2,"label":"Water Alarm",
                 "eventLabel":"Water leak detected","parameters":{}}}""";
        event(ev);
        String base = "Nodes/22/Events/Notification/0/";
        assertEquals("Water Alarm: Water leak detected", value(base + "Label"));
        assertEquals(1L, value(base + "Count"));
        assertTrue(((String) value(base + "Args")).contains("\"eventLabel\":\"Water leak detected\""));
        event(ev);
        assertEquals(2L, value(base + "Count"));

        event("""
                {"source":"node","event":"notification","nodeId":20,"ccId":111,
                 "args":{"eventType":6,"eventTypeLabel":"Arm Away","dataType":0,"dataTypeLabel":"None",
                 "eventData":null}}""");
        assertEquals("Arm Away: None", value("Nodes/20/Events/Entry Control/0/Label"));

        // Events survive a reconnect (values stay, quality comes back Good) and pass the path parser.
        projector.disconnected("gone", NOW);
        assertEquals(QualityCode.Bad_NotConnected, quality(base + "Count"));
        projector.connected(network(), NOW);
        assertEquals(2L, value(base + "Count"));
        assertEquals(QualityCode.Good, quality(base + "Count"));
        TagPathParser.parse("[ZWave]" + base + "Label");
    }
}
