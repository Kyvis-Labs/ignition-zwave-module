package com.kyvislabs.zwave.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.kyvislabs.zwave.client.event.ZWaveEvent;
import com.kyvislabs.zwave.client.model.NodeStatus;
import com.kyvislabs.zwave.client.model.ValueId;
import com.kyvislabs.zwave.client.model.ZWaveNetwork;
import com.kyvislabs.zwave.client.model.ZWaveNode;
import com.kyvislabs.zwave.client.model.ZWaveValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ZWaveClientTest {

    static final ValueId WATER_ALARM = ValueId.of(113, 0, "Water Alarm", "Sensor status");

    static final ZWaveClientOptions FAST = new ZWaveClientOptions(
            Duration.ofSeconds(2), Duration.ofSeconds(2),
            Duration.ofMillis(50), Duration.ofMillis(200), Duration.ofSeconds(1));

    FakeZWaveServer server;
    ZWaveClient client;
    final Recorder rec = new Recorder();

    static final class Recorder implements ZWaveListener {
        final BlockingQueue<ZWaveNetwork> connected = new LinkedBlockingQueue<>();
        final BlockingQueue<String> disconnected = new LinkedBlockingQueue<>();
        final BlockingQueue<String> failed = new LinkedBlockingQueue<>();
        final BlockingQueue<ZWaveEvent> events = new LinkedBlockingQueue<>();

        @Override
        public void onConnected(ZWaveNetwork network) {
            connected.add(network);
        }

        @Override
        public void onDisconnected(String reason) {
            disconnected.add(reason);
        }

        @Override
        public void onConnectFailed(String reason) {
            failed.add(reason);
        }

        @Override
        public void onEvent(ZWaveEvent event) {
            events.add(event);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        server = new FakeZWaveServer().begin();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (client != null) {
            client.close();
        }
        server.stop(500);
    }

    ZWaveNetwork connect() throws InterruptedException {
        client = new ZWaveClient(java.net.URI.create(server.url()), FAST, rec);
        client.start();
        ZWaveNetwork net = rec.connected.poll(5, TimeUnit.SECONDS);
        assertNotNull(net, "connected; failures: " + rec.failed);
        return net;
    }

    <T extends ZWaveEvent> T nextEvent(Class<T> type) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            ZWaveEvent e = rec.events.poll(100, TimeUnit.MILLISECONDS);
            if (type.isInstance(e)) {
                return type.cast(e);
            }
        }
        throw new AssertionError("no " + type.getSimpleName());
    }

    @Test
    void handshakeBuildsTheNetwork() throws Exception {
        ZWaveNetwork net = connect();
        assertEquals(ConnectionState.CONNECTED, client.state());
        assertEquals(17, net.nodes().size());
        assertEquals(3735928559L, net.homeId());

        ZWaveNode n22 = net.node(22).orElseThrow();
        assertEquals("utility leak sensor", n22.name());
        assertEquals("kitchen", n22.location());
        assertEquals(NodeStatus.ASLEEP, n22.status());
        assertTrue(n22.isSleepingNode());
        assertEquals(21600, n22.wakeUpIntervalSeconds().orElseThrow());
        assertTrue(n22.batteryLevel().isPresent());
        ZWaveValue leak = n22.value(WATER_ALARM).orElseThrow();
        assertEquals(0, leak.value().getAsInt());
        assertEquals("idle", leak.stateLabel());

        assertNull(net.node(5).orElseThrow().name(), "node 5 is unnamed");
        assertEquals("Node 5", net.node(5).orElseThrow().displayName());

        assertEquals("set_api_schema", server.received.get(0).get("command").getAsString());
        assertEquals(44, server.received.get(0).get("schemaVersion").getAsInt());
        assertEquals("start_listening", server.received.get(1).get("command").getAsString());
    }

    @Test
    void refusesServersWithoutSchema44() throws Exception {
        server.versionMessage = "{\"type\":\"version\",\"homeId\":1,\"driverVersion\":\"x\","
                + "\"serverVersion\":\"1.0.0\",\"minSchemaVersion\":0,\"maxSchemaVersion\":40}";
        client = new ZWaveClient(java.net.URI.create(server.url()), FAST, rec);
        client.start();
        String why = rec.failed.poll(5, TimeUnit.SECONDS);
        assertNotNull(why);
        assertTrue(why.contains("does not include 44"), why);
        assertEquals(0, server.commandCount("set_api_schema"));
        assertTrue(client.lastError().orElse("").contains("does not include 44"));
    }

    @Test
    void commandsCorrelateAndReportErrors() throws Exception {
        connect();
        Instant ts = client.getValueTimestamp(22, WATER_ALARM).get(3, TimeUnit.SECONDS).orElseThrow();
        assertEquals(Instant.ofEpochMilli(1764791352700L), ts);
        assertEquals(0, client.getValue(22, WATER_ALARM).get(3, TimeUnit.SECONDS).getAsInt());

        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> client.getValue(999, WATER_ALARM).get(3, TimeUnit.SECONDS));
        ZWaveException z = assertInstanceOf(ZWaveException.class, ex.getCause());
        assertEquals(ZWaveException.NODE_NOT_FOUND, z.getErrorCode());
        assertEquals(999, z.getArgs().get("nodeId").getAsInt());
    }

    @Test
    void commandTimesOut() throws Exception {
        connect();
        server.ignore.add("node.ping");
        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> client.ping(20, Duration.ofMillis(300)).get(3, TimeUnit.SECONDS));
        assertEquals(ZWaveException.TIMEOUT, ((ZWaveException) ex.getCause()).getErrorCode());
    }

    @Test
    void eventsUpdateTheModel() throws Exception {
        connect();
        server.push("{\"source\":\"node\",\"event\":\"value updated\",\"nodeId\":22,\"args\":{"
                + "\"commandClassName\":\"Notification\",\"commandClass\":113,\"endpoint\":0,"
                + "\"property\":\"Water Alarm\",\"propertyKey\":\"Sensor status\",\"newValue\":2,\"prevValue\":0,"
                + "\"propertyName\":\"Water Alarm\",\"propertyKeyName\":\"Sensor status\"}}");
        ZWaveEvent.ValueChanged vc = nextEvent(ZWaveEvent.ValueChanged.class);
        assertEquals(22, vc.nodeId());
        assertEquals(2, vc.value().value().getAsInt());
        assertEquals("Water leak detected", vc.value().stateLabel(), "metadata carried over from state");
        assertEquals(2, client.cachedValue(22, WATER_ALARM).orElseThrow().value().getAsInt());

        server.push("{\"source\":\"node\",\"event\":\"wake up\",\"nodeId\":12,\"oldStatus\":1}");
        ZWaveEvent.NodeStatusChanged sc = nextEvent(ZWaveEvent.NodeStatusChanged.class);
        assertEquals(NodeStatus.AWAKE, sc.status());
        assertEquals(NodeStatus.ASLEEP, sc.oldStatus());
        assertEquals(NodeStatus.AWAKE, client.network().orElseThrow().node(12).orElseThrow().status());

        server.push("{\"source\":\"node\",\"event\":\"statistics updated\",\"nodeId\":5,"
                + "\"statistics\":{\"commandsTX\":1,\"lastSeen\":\"2030-01-01T00:00:00.000Z\"}}");
        nextEvent(ZWaveEvent.NodeStatistics.class);
        assertEquals(Instant.parse("2030-01-01T00:00:00Z"),
                client.network().orElseThrow().node(5).orElseThrow().lastSeen());

        server.push("{\"source\":\"driver\",\"event\":\"something new\"}");
        ZWaveEvent.Other other = nextEvent(ZWaveEvent.Other.class);
        assertEquals("something new", other.event());
    }

    @Test
    void reconnectsWithAFreshNetwork() throws Exception {
        ZWaveNetwork first = connect();
        server.dropAll();
        assertNotNull(rec.disconnected.poll(5, TimeUnit.SECONDS));
        ZWaveNetwork second = rec.connected.poll(5, TimeUnit.SECONDS);
        assertNotNull(second, "reconnected");
        assertNotSame(first, second);
        assertEquals(17, second.nodes().size());
        assertEquals(2, server.commandCount("start_listening"));
    }

    @Test
    void retriesWhileTheDriverIsNotReady() throws Exception {
        server.tryAgainLater.set(2);
        connect();
        assertEquals(2, rec.failed.size());
        assertTrue(rec.failed.peek().contains("not ready"), rec.failed.peek());
        assertEquals(3, server.opened.get());
    }

    @Test
    void detectsAHalfOpenConnection() throws Exception {
        connect();
        server.silent = true;
        var inFlight = client.ping(20, null);
        String why = rec.disconnected.poll(8, TimeUnit.SECONDS);
        assertNotNull(why, "dropped after missing pongs");
        assertTrue(client.state() != ConnectionState.CONNECTED, "state " + client.state());
        ExecutionException ex = assertThrows(ExecutionException.class, () -> inFlight.get(3, TimeUnit.SECONDS));
        assertEquals(ZWaveException.CONNECTION, ((ZWaveException) ex.getCause()).getErrorCode());
        assertTrue(client.network().isEmpty());

        server.silent = false;
        assertNotNull(rec.connected.poll(8, TimeUnit.SECONDS), "reconnected once the server answers");
    }

    @Test
    void closeStopsReconnecting() throws Exception {
        connect();
        client.close();
        assertEquals(ConnectionState.CLOSED, client.state());
        int opened = server.opened.get();
        Thread.sleep(500);
        assertEquals(opened, server.opened.get());
        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> client.ping(20, null).get(1, TimeUnit.SECONDS));
        assertEquals(ZWaveException.CONNECTION, ((ZWaveException) ex.getCause()).getErrorCode());
    }
}
