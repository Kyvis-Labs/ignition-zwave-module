package com.kyvislabs.zwave.client;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kyvislabs.zwave.client.event.EventParser;
import com.kyvislabs.zwave.client.event.ZWaveEvent;
import com.kyvislabs.zwave.client.model.NodeStatus;
import com.kyvislabs.zwave.client.model.ServerVersion;
import com.kyvislabs.zwave.client.model.SetValueResult;
import com.kyvislabs.zwave.client.model.ValueId;
import com.kyvislabs.zwave.client.model.ZWaveNetwork;
import com.kyvislabs.zwave.client.model.ZWaveNode;
import com.kyvislabs.zwave.client.model.ZWaveValue;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.framing.CloseFrame;
import org.java_websocket.handshake.ServerHandshake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client for Z-Wave JS Server (the websocket API in zwave-js-ui, port 3000).
 *
 * <p>{@link #start()} connects and keeps reconnecting until {@link #close()}. Each connection does
 * the full handshake (version → schema check → {@code set_api_schema} → {@code start_listening}) and
 * builds a fresh {@link ZWaveNetwork}; nothing is carried over from the previous connection. While
 * connected, events are applied to that model and passed to the {@link ZWaveListener}.
 *
 * <p>Threads: websocket I/O on Java-WebSocket's threads; model changes and listener callbacks on
 * one dispatcher thread; command futures complete on a separate thread, so a slow
 * {@code thenAccept} can't stall reading. A ping every {@code connectionLostTimeout} detects a
 * half-open socket.
 */
public final class ZWaveClient implements AutoCloseable {

    /** The API schema this client speaks, and the minimum it accepts. */
    public static final int SCHEMA_VERSION = 44;

    private static final Logger LOGGER = LoggerFactory.getLogger(ZWaveClient.class);
    private static final int CLOSE_TRY_AGAIN_LATER = 1013;

    private final URI uri;
    private final ZWaveClientOptions options;
    private final ZWaveListener listener;

    private final ScheduledExecutorService scheduler;
    private final ExecutorService dispatcher;
    private final ExecutorService completer;

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final AtomicLong messageIds = new AtomicLong();
    private final Object lock = new Object();

    // guarded by lock
    private Session session;
    private int failedAttempts;
    private ScheduledFuture<?> reconnectTask;
    private boolean started;
    private boolean closed;

    private volatile ConnectionState state = ConnectionState.DISCONNECTED;
    private volatile ZWaveNetwork network;
    private volatile ServerVersion serverVersion;
    private volatile String lastError;
    private volatile Instant lastConnect;

    private record Pending(String command, CompletableFuture<JsonObject> future, Session session,
                           boolean internal, ScheduledFuture<?> timeout) {
    }

    public ZWaveClient(URI uri, ZWaveClientOptions options, ZWaveListener listener) {
        this.uri = uri;
        this.options = options != null ? options : ZWaveClientOptions.defaults();
        this.listener = listener;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(threads("zwave-client-scheduler"));
        this.dispatcher = Executors.newSingleThreadExecutor(threads("zwave-client-dispatch"));
        this.completer = Executors.newSingleThreadExecutor(threads("zwave-client-results"));
    }

    public ZWaveClient(String url, ZWaveListener listener) {
        this(URI.create(url), ZWaveClientOptions.defaults(), listener);
    }

    // ---------------------------------------------------------------- lifecycle

    /** Starts connecting. Returns at once; progress arrives through the listener. */
    public void start() {
        synchronized (lock) {
            if (started || closed) {
                return;
            }
            started = true;
        }
        connectNow();
    }

    /** Disconnects and stops reconnecting. Pending commands fail. Idempotent. */
    @Override
    public void close() {
        Session s;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            if (reconnectTask != null) {
                reconnectTask.cancel(false);
            }
            s = session;
            session = null;
        }
        boolean wasConnected = state == ConnectionState.CONNECTED;
        state = ConnectionState.CLOSED;
        network = null;
        failPending(null, new ZWaveException(ZWaveException.CONNECTION, "client closed"));
        if (s != null) {
            s.closeConnection(CloseFrame.NORMAL, "client closed");
        }
        if (wasConnected) {
            dispatch(() -> safe(() -> listener.onDisconnected("client closed")));
        }
        dispatcher.shutdown();
        completer.shutdown();
        scheduler.shutdownNow();
        try {
            dispatcher.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public ConnectionState state() {
        return state;
    }

    public boolean isConnected() {
        return state == ConnectionState.CONNECTED;
    }

    /** The current network model, or empty when not connected. */
    public Optional<ZWaveNetwork> network() {
        return Optional.ofNullable(network);
    }

    /** The {@code version} message of the current or most recent connection. */
    public Optional<ServerVersion> serverVersion() {
        return Optional.ofNullable(serverVersion);
    }

    /** Why the most recent connection failed or ended; kept after a later successful connect. */
    public Optional<String> lastError() {
        return Optional.ofNullable(lastError);
    }

    public Optional<Instant> lastConnect() {
        return Optional.ofNullable(lastConnect);
    }

    public URI uri() {
        return uri;
    }

    private void connectNow() {
        Session s;
        synchronized (lock) {
            if (closed) {
                return;
            }
            reconnectTask = null;
            s = new Session(uri, (int) options.connectTimeout().toMillis());
            s.setConnectionLostTimeout((int) Math.max(0, options.connectionLostTimeout().toSeconds()));
            session = s;
            state = ConnectionState.CONNECTING;
        }
        LOGGER.debug("Connecting to {}", uri);
        long watchdogMs = options.connectTimeout().toMillis() + 2 * options.requestTimeout().toMillis();
        schedule(() -> {
            if (isCurrent(s) && state != ConnectionState.CONNECTED) {
                s.failReason = "handshake did not complete within " + watchdogMs / 1000 + " s";
                s.closeConnection(CloseFrame.ABNORMAL_CLOSE, s.failReason);
            }
        }, watchdogMs);
        s.connect();
    }

    private void scheduleReconnect() {
        synchronized (lock) {
            if (closed || reconnectTask != null) {
                return;
            }
            long initial = Math.max(1, options.reconnectInitial().toMillis());
            long max = Math.max(initial, options.reconnectMax().toMillis());
            int n = Math.min(failedAttempts, 20);
            long delay = Math.min(max, initial << n);
            failedAttempts++;
            LOGGER.debug("Reconnecting to {} in {} ms", uri, delay);
            reconnectTask = schedule(this::connectNow, delay);
        }
    }

    private boolean isCurrent(Session s) {
        synchronized (lock) {
            return s == session && !closed;
        }
    }

    // ---------------------------------------------------------------- inbound

    private void onMessage(Session s, String raw) {
        if (!isCurrent(s)) {
            return;
        }
        JsonObject msg;
        try {
            msg = JsonParser.parseString(raw).getAsJsonObject();
        } catch (RuntimeException e) {
            LOGGER.warn("Ignoring unparseable message from {}: {}", uri, abbreviate(raw));
            return;
        }
        String type = ZWaveJson.string(msg, "type");
        if ("version".equals(type)) {
            onVersion(s, msg);
        } else if ("result".equals(type)) {
            onResult(msg);
        } else if ("event".equals(type)) {
            JsonObject ev = ZWaveJson.object(msg, "event");
            if (ev != null) {
                dispatch(() -> onEvent(s, ev));
            }
        } else {
            LOGGER.debug("Ignoring message of type {}", type);
        }
    }

    private void onVersion(Session s, JsonObject msg) {
        ServerVersion v = ServerVersion.fromJson(msg);
        serverVersion = v;
        if (v.maxSchemaVersion() < SCHEMA_VERSION || v.minSchemaVersion() > SCHEMA_VERSION) {
            s.failReason = "server schema " + v.minSchemaVersion() + "-" + v.maxSchemaVersion()
                    + " does not include " + SCHEMA_VERSION + " (server " + v.serverVersion()
                    + ", driver " + v.driverVersion() + "); update zwave-js-ui";
            s.closeConnection(CloseFrame.NORMAL, s.failReason);
            return;
        }
        LOGGER.info("Connected to Z-Wave JS Server {} (driver {}, home {}), using schema {}",
                v.serverVersion(), v.driverVersion(), v.homeIdHex(), SCHEMA_VERSION);
        JsonObject schema = new JsonObject();
        schema.addProperty("schemaVersion", SCHEMA_VERSION);
        send(s, "set_api_schema", schema, options.requestTimeout(), true)
                .thenCompose(r -> send(s, "start_listening", new JsonObject(), options.requestTimeout(), true))
                .whenComplete((result, err) -> {
                    if (err != null) {
                        Throwable cause = unwrap(err);
                        s.failReason = "handshake failed: " + cause.getMessage();
                        s.closeConnection(CloseFrame.NORMAL, s.failReason);
                    } else {
                        JsonObject st = ZWaveJson.object(result, "state");
                        dispatch(() -> onListening(s, v, st));
                    }
                });
    }

    private void onListening(Session s, ServerVersion v, JsonObject st) {
        if (!isCurrent(s)) {
            return;
        }
        if (st == null) {
            s.failReason = "start_listening returned no state";
            s.closeConnection(CloseFrame.NORMAL, s.failReason);
            return;
        }
        ZWaveNetwork net;
        try {
            net = new ZWaveNetwork(v, SCHEMA_VERSION, st);
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error("Could not build the network from start_listening", e);
            s.failReason = "could not parse network state: " + e;
            s.closeConnection(CloseFrame.NORMAL, s.failReason);
            return;
        }
        synchronized (lock) {
            if (s != session) {
                return;
            }
            network = net;
            failedAttempts = 0;
            lastConnect = Instant.now();
            state = ConnectionState.CONNECTED;
        }
        LOGGER.info("Listening: {} nodes", net.nodes().size());
        safe(() -> listener.onConnected(net));
    }

    private void onResult(JsonObject msg) {
        String id = ZWaveJson.string(msg, "messageId");
        Pending p = id != null ? pending.remove(id) : null;
        if (p == null) {
            LOGGER.debug("Result for unknown or timed-out messageId {}", id);
            return;
        }
        if (p.timeout() != null) {
            p.timeout().cancel(false);
        }
        Runnable complete;
        if (ZWaveJson.bool(msg, "success", false)) {
            JsonObject result = ZWaveJson.object(msg, "result");
            JsonObject r = result != null ? result : new JsonObject();
            complete = () -> p.future().complete(r);
        } else {
            ZWaveException ex = ZWaveException.fromResult(p.command(), msg);
            complete = () -> p.future().completeExceptionally(ex);
        }
        if (p.internal()) {
            // The handshake chain runs on the read thread so start_listening's state is queued
            // to the dispatcher before any event that follows it.
            complete.run();
        } else {
            complete(complete);
        }
    }

    private void onEvent(Session s, JsonObject ev) {
        ZWaveNetwork net = network;
        if (!isCurrent(s) || net == null) {
            return;
        }
        ZWaveEvent e = EventParser.parse(ev, (nodeId, id) ->
                net.node(nodeId).flatMap(n -> n.value(id)).orElse(null));
        apply(net, e);
        if (e instanceof ZWaveEvent.Other o) {
            LOGGER.debug("Unhandled event {} / {}", o.source(), o.event());
        }
        safe(() -> listener.onEvent(e));
    }

    /** Applies an event to the model. Dispatcher thread only. */
    static void apply(ZWaveNetwork net, ZWaveEvent e) {
        if (e instanceof ZWaveEvent.ValueChanged vc) {
            net.node(vc.nodeId()).ifPresent(n -> {
                if (vc.change() == ZWaveEvent.ValueChange.REMOVED) {
                    n.removeValue(vc.value().id());
                } else {
                    n.putValue(vc.value());
                }
            });
        } else if (e instanceof ZWaveEvent.MetadataUpdated mu) {
            net.node(mu.nodeId()).ifPresent(n -> n.putValue(mu.value()));
        } else if (e instanceof ZWaveEvent.NodeStatusChanged sc) {
            net.node(sc.nodeId()).ifPresent(n -> {
                n.setStatus(sc.status());
                if (sc.status() == NodeStatus.AWAKE || sc.status() == NodeStatus.ALIVE) {
                    n.seen(Instant.now());
                }
            });
        } else if (e instanceof ZWaveEvent.NodeStatistics ns) {
            net.node(ns.nodeId()).ifPresent(n -> {
                n.seen(ns.lastSeen());
                n.setStatistics(ns.statistics());
            });
        } else if (e instanceof ZWaveEvent.ControllerStatistics cs) {
            net.setControllerStatistics(cs.statistics());
        } else if (e instanceof ZWaveEvent.NodeReady r) {
            ZWaveNode fresh = r.node();
            net.node(r.nodeId()).ifPresent(old -> fresh.seen(old.lastSeen()));
            fresh.setReady(true);
            net.putNode(fresh);
        } else if (e instanceof ZWaveEvent.InterviewCompleted ic) {
            net.node(ic.nodeId()).ifPresent(n -> n.setInterviewStage("Complete"));
        } else if (e instanceof ZWaveEvent.NodeAdded na) {
            net.putNode(na.node());
        } else if (e instanceof ZWaveEvent.NodeRemoved nr) {
            net.removeNode(nr.nodeId());
        }
    }

    private void onClose(Session s, int code, String reason, boolean remote) {
        boolean wasConnected;
        String why;
        synchronized (lock) {
            if (s != session) {
                return;
            }
            session = null;
            wasConnected = state == ConnectionState.CONNECTED;
            network = null;
            state = closed ? ConnectionState.CLOSED : ConnectionState.DISCONNECTED;
            why = describeClose(s, code, reason);
            lastError = why;
        }
        failPending(s, new ZWaveException(ZWaveException.CONNECTION, "connection closed: " + why));
        if (code == CLOSE_TRY_AGAIN_LATER) {
            LOGGER.info("Z-Wave JS Server at {} is not ready yet; retrying", uri);
        } else if (wasConnected) {
            LOGGER.warn("Disconnected from {}: {}", uri, why);
        } else {
            LOGGER.debug("Connect to {} failed: {}", uri, why);
        }
        dispatch(() -> safe(() -> {
            if (wasConnected) {
                listener.onDisconnected(why);
            } else {
                listener.onConnectFailed(why);
            }
        }));
        scheduleReconnect();
    }

    private static String describeClose(Session s, int code, String reason) {
        if (s.failReason != null) {
            return s.failReason;
        }
        if (code == CLOSE_TRY_AGAIN_LATER) {
            return "server driver not ready (1013)";
        }
        String detail = reason != null && !reason.isBlank() ? reason
                : s.lastException != null ? s.lastException.toString() : "no reason given";
        return detail + " (" + code + ")";
    }

    // ---------------------------------------------------------------- outbound

    /**
     * Sends a command and completes with its {@code result} object (empty if the server sent
     * none), or fails with {@link ZWaveException}. {@code timeout} null or zero waits forever, which
     * is what a command addressed to a sleeping node may need.
     */
    public CompletableFuture<JsonObject> command(String command, JsonObject params, Duration timeout) {
        Session s;
        synchronized (lock) {
            s = state == ConnectionState.CONNECTED ? session : null;
        }
        if (s == null) {
            return CompletableFuture.failedFuture(new ZWaveException(ZWaveException.CONNECTION, "not connected"));
        }
        return send(s, command, params, timeout, false);
    }

    public CompletableFuture<JsonObject> command(String command, JsonObject params) {
        return command(command, params, options.requestTimeout());
    }

    private CompletableFuture<JsonObject> send(Session s, String command, JsonObject params, Duration timeout,
                                               boolean internal) {
        String id = Long.toString(messageIds.incrementAndGet());
        JsonObject msg = params != null ? params.deepCopy() : new JsonObject();
        msg.addProperty("messageId", id);
        msg.addProperty("command", command);
        CompletableFuture<JsonObject> f = new CompletableFuture<>();
        ScheduledFuture<?> t = null;
        if (timeout != null && !timeout.isZero() && !timeout.isNegative()) {
            t = schedule(() -> {
                Pending p = pending.remove(id);
                if (p != null) {
                    ZWaveException ex = new ZWaveException(ZWaveException.TIMEOUT,
                            command + " timed out after " + timeout.toMillis() + " ms");
                    if (internal) {
                        p.future().completeExceptionally(ex);
                    } else {
                        complete(() -> p.future().completeExceptionally(ex));
                    }
                }
            }, timeout.toMillis());
        }
        pending.put(id, new Pending(command, f, s, internal, t));
        try {
            s.send(msg.toString());
        } catch (RuntimeException e) {
            Pending p = pending.remove(id);
            if (p != null && p.timeout() != null) {
                p.timeout().cancel(false);
            }
            f.completeExceptionally(new ZWaveException(ZWaveException.CONNECTION,
                    "send failed: " + e.getMessage(), null, null, e));
        }
        return f;
    }

    private static JsonObject nodeParams(int nodeId) {
        JsonObject p = new JsonObject();
        p.addProperty("nodeId", nodeId);
        return p;
    }

    private static JsonObject valueParams(int nodeId, ValueId id) {
        JsonObject p = nodeParams(nodeId);
        p.add("valueId", id.toJson());
        return p;
    }

    /** {@code node.get_value}: the driver's cached value (no radio traffic). */
    public CompletableFuture<JsonElement> getValue(int nodeId, ValueId id) {
        return command("node.get_value", valueParams(nodeId, id))
                .thenApply(r -> r.has("value") ? r.get("value") : JsonNull.INSTANCE);
    }

    /** {@code node.get_value_timestamp}: when the driver last received the value; empty if never. */
    public CompletableFuture<Optional<Instant>> getValueTimestamp(int nodeId, ValueId id) {
        return command("node.get_value_timestamp", valueParams(nodeId, id))
                .thenApply(r -> Optional.ofNullable(ZWaveJson.instant(r, "timestamp")));
    }

    /** {@code node.refresh_values}. For a sleeping node it completes only after the node wakes. */
    public CompletableFuture<Void> refreshValues(int nodeId, Duration timeout) {
        return command("node.refresh_values", nodeParams(nodeId), timeout).thenApply(r -> null);
    }

    /** {@code node.ping}: true if the node answered. */
    public CompletableFuture<Boolean> ping(int nodeId, Duration timeout) {
        return command("node.ping", nodeParams(nodeId), timeout)
                .thenApply(r -> ZWaveJson.bool(r, "responded", false));
    }

    /** {@code node.poll_value}: asks the device for the current value. */
    public CompletableFuture<JsonElement> pollValue(int nodeId, ValueId id, Duration timeout) {
        return command("node.poll_value", valueParams(nodeId, id), timeout)
                .thenApply(r -> r.has("value") ? r.get("value") : JsonNull.INSTANCE);
    }

    /**
     * {@code node.set_value}. <b>Writes to a device.</b> The server answers only when the driver's
     * setValue settles, which for a sleeping node is after it wakes: pass a null timeout there and
     * don't make anyone wait on the future.
     */
    public CompletableFuture<SetValueResult> setValue(int nodeId, ValueId id, JsonElement value,
                                                      JsonObject setOptions, Duration timeout) {
        JsonObject p = valueParams(nodeId, id);
        p.add("value", value != null ? value : JsonNull.INSTANCE);
        if (setOptions != null) {
            p.add("options", setOptions);
        }
        return command("node.set_value", p, timeout).thenApply(SetValueResult::fromCommandResult);
    }

    /** The raw state dump of one node from the current model, for diagnostics. */
    public Optional<JsonObject> rawNodeState(int nodeId) {
        ZWaveNetwork net = network;
        return net == null ? Optional.empty() : net.node(nodeId).map(ZWaveNode::rawState);
    }

    /** The cached value from the model, without a round trip. */
    public Optional<ZWaveValue> cachedValue(int nodeId, ValueId id) {
        ZWaveNetwork net = network;
        return net == null ? Optional.empty() : net.node(nodeId).flatMap(n -> n.value(id));
    }

    // ---------------------------------------------------------------- helpers

    private void failPending(Session s, ZWaveException ex) {
        for (Map.Entry<String, Pending> e : pending.entrySet()) {
            Pending p = e.getValue();
            if ((s == null || p.session() == s) && pending.remove(e.getKey(), p)) {
                if (p.timeout() != null) {
                    p.timeout().cancel(false);
                }
                if (p.internal()) {
                    p.future().completeExceptionally(ex);
                } else {
                    complete(() -> p.future().completeExceptionally(ex));
                }
            }
        }
    }

    private void dispatch(Runnable r) {
        try {
            dispatcher.execute(() -> {
                try {
                    r.run();
                } catch (RuntimeException | LinkageError e) {
                    // Keep the dispatcher thread alive; one bad message must not stall the rest.
                    LOGGER.error("Z-Wave client dispatch failed", e);
                }
            });
        } catch (RejectedExecutionException ignored) {
            // closed
        }
    }

    private void complete(Runnable r) {
        try {
            completer.execute(r);
        } catch (RejectedExecutionException e) {
            r.run();
        }
    }

    private ScheduledFuture<?> schedule(Runnable r, long delayMs) {
        try {
            return scheduler.schedule(() -> safe(r), delayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            return null;
        }
    }

    private static void safe(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("Z-Wave client callback failed", e);
        }
    }

    private static Throwable unwrap(Throwable t) {
        while ((t instanceof java.util.concurrent.CompletionException
                || t instanceof java.util.concurrent.ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    private static String abbreviate(String s) {
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }

    private static ThreadFactory threads(String name) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, name + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    /** One websocket connection attempt. */
    private final class Session extends WebSocketClient {

        volatile String failReason;
        volatile Exception lastException;

        Session(URI uri, int connectTimeoutMs) {
            super(uri, new Draft_6455(), Map.of(), connectTimeoutMs);
        }

        @Override
        public void onOpen(ServerHandshake handshake) {
            LOGGER.debug("Socket open to {}", uri);
        }

        @Override
        public void onMessage(String message) {
            ZWaveClient.this.onMessage(this, message);
        }

        @Override
        public void onClose(int code, String reason, boolean remote) {
            ZWaveClient.this.onClose(this, code, reason, remote);
        }

        @Override
        public void onError(Exception ex) {
            lastException = ex;
            LOGGER.debug("Websocket error on {}", uri, ex);
        }
    }
}
