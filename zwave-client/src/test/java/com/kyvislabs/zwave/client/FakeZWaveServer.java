package com.kyvislabs.zwave.client;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.java_websocket.WebSocket;
import org.java_websocket.framing.Framedata;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

/** A stand-in Z-Wave JS Server on localhost that replays the Phase 0 fixtures. */
public class FakeZWaveServer extends WebSocketServer {

    volatile String versionMessage;
    final String stateResult;
    /** Close this many new connections with 1013 before accepting one. */
    final AtomicInteger tryAgainLater = new AtomicInteger();
    /** Answer nothing: no results, no pongs. Models a half-open socket. */
    volatile boolean silent;
    /** Commands to leave unanswered. */
    public final Set<String> ignore = ConcurrentHashMap.newKeySet();
    public final List<JsonObject> received = new CopyOnWriteArrayList<>();
    final AtomicInteger opened = new AtomicInteger();
    /** SetValueStatus code returned for node.set_value. */
    public volatile int setValueStatus = 255;
    private final CountDownLatch startedLatch = new CountDownLatch(1);

    public FakeZWaveServer() throws Exception {
        super(new InetSocketAddress("127.0.0.1", 0));
        setReuseAddr(true);
        setConnectionLostTimeout(0);
        versionMessage = FixtureTest.load("version.json").toString();
        stateResult = FixtureTest.load("start_listening.json").getAsJsonObject("result").toString();
    }

    public FakeZWaveServer begin() throws InterruptedException {
        start();
        if (!startedLatch.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("fake server did not start");
        }
        return this;
    }

    public String url() {
        return "ws://127.0.0.1:" + getPort();
    }

    public void push(String eventJson) {
        broadcast("{\"type\":\"event\",\"event\":" + eventJson + "}");
    }

    void dropAll() {
        for (WebSocket c : getConnections()) {
            c.close(1001, "going away");
        }
    }

    public long commandCount(String command) {
        return received.stream().filter(m -> command.equals(m.get("command").getAsString())).count();
    }

    @Override
    public void onStart() {
        startedLatch.countDown();
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        opened.incrementAndGet();
        if (tryAgainLater.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            conn.close(1013, "Try Again Later");
            return;
        }
        conn.send(versionMessage);
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        JsonObject m = JsonParser.parseString(message).getAsJsonObject();
        received.add(m);
        String cmd = m.get("command").getAsString();
        String id = m.get("messageId").getAsString();
        if (silent || ignore.contains(cmd)) {
            return;
        }
        switch (cmd) {
            case "set_api_schema" -> ok(conn, id, "{}");
            case "start_listening" -> ok(conn, id, stateResult);
            case "node.get_value_timestamp" -> ok(conn, id, "{\"timestamp\":1764791352700}");
            case "node.get_value" -> {
                if (m.get("nodeId").getAsInt() == 999) {
                    conn.send("{\"type\":\"result\",\"success\":false,\"messageId\":\"" + id
                            + "\",\"errorCode\":\"node_not_found\",\"message\":\"\",\"args\":{\"nodeId\":999}}");
                } else {
                    ok(conn, id, "{\"value\":0}");
                }
            }
            case "node.ping" -> ok(conn, id, "{\"responded\":true}");
            case "node.set_value" -> ok(conn, id, "{\"result\":{\"status\":" + setValueStatus + "}}");
            case "node.refresh_values" -> ok(conn, id, "{}");
            case "node.poll_value" -> ok(conn, id, "{\"value\":true}");
            default -> conn.send("{\"type\":\"result\",\"success\":false,\"messageId\":\"" + id
                    + "\",\"errorCode\":\"unknown_command\"}");
        }
    }

    private static void ok(WebSocket conn, String id, String result) {
        conn.send("{\"type\":\"result\",\"success\":true,\"messageId\":\"" + id + "\",\"result\":" + result + "}");
    }

    @Override
    public void onWebsocketPing(WebSocket conn, Framedata f) {
        if (!silent) {
            super.onWebsocketPing(conn, f);
        }
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
    }
}
