package com.kyvislabs.zwave.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import com.google.gson.JsonObject;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.kyvislabs.zwave.client.FakeZWaveServer;
import com.kyvislabs.zwave.client.ZWaveClient;
import com.kyvislabs.zwave.client.ZWaveClientOptions;
import com.kyvislabs.zwave.client.ZWaveListener;
import com.kyvislabs.zwave.client.event.ZWaveEvent;
import com.kyvislabs.zwave.client.model.ZWaveNetwork;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** Writes and command tags end to end: WriteHandler → real ZWaveClient → fake Z-Wave JS Server. */
class WriteHandlerTest {

    static final String SWITCH = "Nodes/20/Binary Switch/0/targetValue";
    static final String INDICATOR = "Nodes/20/Indicator/0/value";
    static final String WAKE = "Nodes/22/Wake Up/0/wakeUpInterval";

    FakeZWaveServer server;
    ZWaveClient client;
    TagStore store;
    NetworkProjector projector;
    WriteHandler writer;

    @BeforeEach
    void setUp() throws Exception {
        server = new FakeZWaveServer().begin();
        store = new TagStore();
        projector = new NetworkProjector(store, new NetworkProjector.Options("ws://test", false, Set.of(),
                Duration.ofHours(1), Duration.ofHours(24), true));
        projector.started();
        CountDownLatch connected = new CountDownLatch(1);
        client = new ZWaveClient(URI.create(server.url()), ZWaveClientOptions.defaults()
                .withReconnect(Duration.ofMillis(50), Duration.ofMillis(200)), new ZWaveListener() {
            @Override
            public void onConnected(ZWaveNetwork network) {
                projector.connected(network, Instant.now());
                connected.countDown();
            }

            @Override
            public void onDisconnected(String reason) {
                projector.disconnected(reason, Instant.now());
            }

            @Override
            public void onEvent(ZWaveEvent event) {
                projector.event(event, Instant.now());
            }
        });
        client.start();
        assertTrue(connected.await(5, TimeUnit.SECONDS));
        Supplier<ZWaveClient> s = () -> client;
        writer = new WriteHandler(projector, s, LoggerFactory.getLogger("test"), Duration.ofMillis(500));
    }

    @AfterEach
    void tearDown() throws Exception {
        client.close();
        server.stop(500);
    }

    QualityCode write(String path, Object value) throws Exception {
        return writer.write(path, value).get(5, TimeUnit.SECONDS);
    }

    JsonObject lastSent(String command) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (server.commandCount(command) == 0 && System.nanoTime() < end) {
            Thread.sleep(20);
        }
        for (int i = server.received.size() - 1; i >= 0; i--) {
            if (command.equals(server.received.get(i).get("command").getAsString())) {
                return server.received.get(i);
            }
        }
        throw new AssertionError("no " + command);
    }

    String tag(String path) {
        return String.valueOf(store.get(path).value.getValue());
    }

    void awaitTag(String path, String contains) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < end) {
            if (store.get(path) != null && tag(path).contains(contains)) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError(path + " = " + (store.get(path) == null ? null : tag(path)) + ", wanted " + contains);
    }

    @Test
    void successfulWriteSendsSetValue() throws Exception {
        assertEquals(QualityCode.Good, write(SWITCH, true));
        JsonObject sent = lastSent("node.set_value");
        assertEquals(20, sent.get("nodeId").getAsInt());
        assertEquals(37, sent.getAsJsonObject("valueId").get("commandClass").getAsInt());
        assertEquals("targetValue", sent.getAsJsonObject("valueId").get("property").getAsString());
        assertTrue(sent.get("value").getAsBoolean());
        assertEquals("Set Binary Switch/0/targetValue = true", tag("Nodes/20/Commands/LastCommand"));
        awaitTag("Nodes/20/Commands/LastResult", "SUCCESS");
        assertEquals(false, store.get(SWITCH).value.getValue(), "no optimistic update; the driver reports the change");
    }

    @Test
    void deviceAnswersMapToQualities() throws Exception {
        server.setValueStatus = 254;
        assertEquals(QualityCode.Good, write(SWITCH, "on"));
        server.setValueStatus = 1;
        assertEquals(QualityCode.Good_WritePending, write(SWITCH, false));
        server.setValueStatus = 2;
        assertEquals(QualityCode.Bad_Failure, write(SWITCH, true));
        awaitTag("Nodes/20/Commands/LastResult", "FAIL");
        server.setValueStatus = 5;
        assertEquals(QualityCode.Bad_OutOfRange, write(INDICATOR, 10));
        server.setValueStatus = 0;
        assertEquals(QualityCode.Bad_Unsupported, write(INDICATOR, 10));
    }

    @Test
    void refusedLocallyBeforeSending() throws Exception {
        long before = server.commandCount("node.set_value");
        assertEquals(QualityCode.Bad_ReadOnly, write("Nodes/22/Battery/0/level", 50));
        assertEquals(QualityCode.Bad_ReadOnly, write("Nodes/22/Info/Name", "x"));
        assertEquals(QualityCode.Bad_ReadOnly, write("Server/URL", "x"));
        assertEquals(QualityCode.Bad_OutOfRange, write(INDICATOR, 300), "max is 255");
        assertEquals(QualityCode.Bad_OutOfRange, write(SWITCH, "maybe"));
        assertEquals(before, server.commandCount("node.set_value"));
    }

    @Test
    void sleepingNodeQueuesWithoutBlocking() throws Exception {
        server.ignore.add("node.set_value"); // the driver holds it until the node wakes
        long t0 = System.nanoTime();
        assertEquals(QualityCode.Good_WritePending, write(WAKE, 3600));
        assertTrue(System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos(1));
        assertEquals(3600, lastSent("node.set_value").get("value").getAsInt());
        assertTrue(tag("Nodes/22/Commands/LastResult").contains("queued until the node wakes"));
    }

    @Test
    void timeoutOnAnAwakeNode() throws Exception {
        server.ignore.add("node.set_value");
        assertEquals(QualityCode.Error_TimeoutExpired, write(SWITCH, true));
    }

    @Test
    void notConnected() throws Exception {
        client.close();
        assertEquals(QualityCode.Bad_NotConnected, write(SWITCH, true));
    }

    @Test
    void commandTags() throws Exception {
        assertNotNull(store.get("Nodes/20/Commands/Ping"));
        assertEquals(QualityCode.Good, write("Nodes/20/Commands/Ping", true));
        awaitTag("Nodes/20/Commands/LastResult", "Ping: responded");
        assertEquals(false, store.get("Nodes/20/Commands/Ping").value.getValue(), "trigger resets");

        long refreshes = server.commandCount("node.refresh_values");
        assertEquals(QualityCode.Good, write("Nodes/20/Commands/RefreshValues", 1));
        assertEquals(20, lastSent("node.refresh_values").get("nodeId").getAsInt());
        assertTrue(server.commandCount("node.refresh_values") > refreshes);

        assertEquals(QualityCode.Good, write("Nodes/20/Commands/PollValue", "Binary Switch/0/currentValue"));
        awaitTag("Nodes/20/Commands/LastResult", "PollValue Binary Switch/0/currentValue: true");
        assertEquals("Binary Switch/0/currentValue", tag("Nodes/20/Commands/PollValue"));
        assertEquals(QualityCode.Bad_NotFound, write("Nodes/20/Commands/PollValue", "No/Such/value"));

        assertEquals(QualityCode.Good, write("Nodes/20/Commands/DumpState", true));
        assertTrue(tag("Nodes/20/Commands/LastResult").contains("written to the gateway log"));

        // History keeps every outcome, newest first, so results that finish together aren't lost.
        var history = (com.inductiveautomation.ignition.common.Dataset) store.get("Nodes/20/Commands/History").value.getValue();
        assertTrue(history.getRowCount() >= 3, "rows: " + history.getRowCount());
        assertTrue(((String) history.getValueAt(0, "Result")).contains("written to the gateway log"));
        java.util.List<String> results = new java.util.ArrayList<>();
        for (int r = 0; r < history.getRowCount(); r++) {
            results.add((String) history.getValueAt(r, "Result"));
        }
        assertTrue(results.contains("Ping: responded"), results.toString());

        long before = server.commandCount("node.refresh_values");
        assertEquals(QualityCode.Good, write("Commands/RefreshAll", true));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (server.commandCount("node.refresh_values") < before + 16 && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertEquals(before + 16, server.commandCount("node.refresh_values"), "every node but the controller");

        assertEquals(QualityCode.Good, write("Nodes/20/Commands/Ping", false), "false is a no-op");
        assertEquals(QualityCode.Bad_ReadOnly, write("Nodes/20/Commands/LastResult", "x"));
    }

    @Test
    void stateLabelsAndConversions() {
        var leak = projector.target("Nodes/22/Notification/0/Water Alarm/Sensor status").value();
        assertEquals(2, ValueMapping.toJson(leak, "water leak detected").getAsInt());
        assertEquals(0, ValueMapping.toJson(leak, 0).getAsInt());
        var wake = projector.target(WAKE).value();
        assertEquals(3600, ValueMapping.toJson(wake, 3600.0).getAsLong());
        assertThrows(IllegalArgumentException.class, () -> ValueMapping.toJson(wake, 30));
        assertThrows(IllegalArgumentException.class, () -> ValueMapping.toJson(wake, null));
    }
}
