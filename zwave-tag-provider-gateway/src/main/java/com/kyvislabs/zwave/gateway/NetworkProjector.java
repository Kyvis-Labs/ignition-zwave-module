package com.kyvislabs.zwave.gateway;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonObject;
import com.inductiveautomation.ignition.common.Dataset;
import com.inductiveautomation.ignition.common.model.values.BasicQualifiedValue;
import com.inductiveautomation.ignition.common.model.values.QualifiedValue;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.inductiveautomation.ignition.common.util.DatasetBuilder;
import com.kyvislabs.zwave.client.event.ZWaveEvent;
import com.kyvislabs.zwave.client.model.NodeHealth;
import com.kyvislabs.zwave.client.model.NodeStatus;
import com.kyvislabs.zwave.client.model.ValueId;
import com.kyvislabs.zwave.client.model.ValueMetadata;
import com.kyvislabs.zwave.client.model.ZWaveNetwork;
import com.kyvislabs.zwave.client.model.ZWaveNode;
import com.kyvislabs.zwave.client.model.ZWaveValue;

/**
 * Projects the client's network model onto the {@link TagStore}: builds the tree on connect,
 * applies events, sets quality and keeps the health tags current. No Ignition runtime needed, so
 * it is unit-tested against the live fixtures.
 *
 * <p>Quality: a server disconnect makes every tag under {@code Nodes/} Bad_NotConnected (values
 * and timestamps kept). A dead node's value tags are Bad_Stale (8.3 has no CommLost code); its
 * Info tags stay Good so Status=Dead is readable. Asleep nodes stay Good: staleness shows through
 * LastSeen and Overdue.
 */
final class NetworkProjector {

    static final int CC_CONFIGURATION = 112;

    /** Projection options, from the provider settings. */
    record Options(String url, boolean includeConfiguration, Set<Integer> includeNodes,
                   Duration overdueMargin, Duration overdueFallback, boolean statistics) {

        boolean includes(int nodeId) {
            return includeNodes.isEmpty() || includeNodes.contains(nodeId);
        }
    }

    /** The node and value behind a value tag, for writes and commands. */
    record Target(int nodeId, ZWaveNode node, ZWaveValue value, String path) {
    }

    /** Command tags under each node's (and the root) {@code Commands} folder. */
    static final String COMMANDS = "Commands";
    static final List<String> NODE_TRIGGERS = List.of("RefreshValues", "Ping", "DumpState");
    /** Rows kept in each Commands/History dataset, newest first. */
    static final int HISTORY_SIZE = 20;

    /** A value tag whose real timestamp should be fetched with node.get_value_timestamp. */
    record TimestampRequest(int generation, int nodeId, ValueId valueId, String path, QualifiedValue placeholder) {
    }

    private final TagStore store;
    private final Options options;

    private ZWaveNetwork network;
    private boolean connected;
    private int generation;
    private long events;
    /** nodeId → (valueId → full tag path) for the current connection. */
    private final Map<Integer, Map<ValueId, String>> valuePaths = new HashMap<>();
    /** full tag path → (nodeId, valueId), the reverse of valuePaths. */
    private final Map<String, Map.Entry<Integer, ValueId>> pathIndex = new HashMap<>();
    /** Commands folder → recent results (time, text), newest first. Survives reconnects. */
    private final Map<String, Deque<Object[]>> history = new HashMap<>();

    NetworkProjector(TagStore store, Options options) {
        this.store = store;
        this.options = options;
    }

    // ---------------------------------------------------------------- server

    synchronized void started() {
        store.putGood(TagNames.server("Connected"), DataType.Boolean, false);
        store.putGood(TagNames.server("URL"), DataType.String, options.url());
        for (String s : List.of("ServerVersion", "DriverVersion", "HomeId", "LastError")) {
            store.putGood(TagNames.server(s), DataType.String, "");
        }
        store.putGood(TagNames.server("SchemaVersion"), DataType.Int4, 0);
        store.putGood(TagNames.server("LastConnect"), DataType.DateTime, null);
        store.putGood(TagNames.server("LastDisconnect"), DataType.DateTime, null);
        store.putGood(TagNames.server("NodeCount"), DataType.Int4, 0);
        store.putGood(TagNames.server("OverdueCount"), DataType.Int4, 0);
        store.putGood(TagNames.server("DeadCount"), DataType.Int4, 0);
        store.putGood(TagNames.server("EventsReceived"), DataType.Int8, 0L);
        store.putGood(TagNames.server("LastEventTime"), DataType.DateTime, null);
        store.folder(TagNames.NODES);
        commandTags(COMMANDS, List.of("RefreshAll"));
    }

    private void commandTags(String folder, List<String> triggers) {
        for (String t : triggers) {
            if (store.get(folder + "/" + t) == null) {
                store.put(folder + "/" + t, DataType.Boolean,
                        new BasicQualifiedValue(false, QualityCode.Good, new Date()), WRITABLE);
            }
        }
        for (String t : List.of("LastCommand", "LastResult")) {
            if (store.get(folder + "/" + t) == null) {
                store.putGood(folder + "/" + t, DataType.String, "");
            }
        }
        if (store.get(folder + "/LastResultTime") == null) {
            store.putGood(folder + "/LastResultTime", DataType.DateTime, null);
        }
        if (store.get(folder + "/History") == null) {
            store.putGood(folder + "/History", DataType.DataSet, historyDataset(folder));
        }
    }

    private Dataset historyDataset(String folder) {
        DatasetBuilder b = DatasetBuilder.newBuilder().colNames("Time", "Result").colTypes(Date.class, String.class);
        for (Object[] row : history.getOrDefault(folder, new ArrayDeque<>())) {
            b.addRow(row);
        }
        return b.build();
    }

    private static final Map<String, Object> WRITABLE = Map.of("readOnly", false);

    /**
     * Rebuilds everything from a fresh network. Tags of nodes or values that no longer exist are
     * removed. Returns the timestamp lookups to run for the new value tags.
     */
    synchronized List<TimestampRequest> connected(ZWaveNetwork net, Instant now) {
        generation++;
        network = net;
        connected = true;
        valuePaths.clear();
        pathIndex.clear();
        var v = net.version();
        store.putGood(TagNames.server("ServerVersion"), DataType.String, v.serverVersion());
        store.putGood(TagNames.server("DriverVersion"), DataType.String, v.driverVersion());
        store.putGood(TagNames.server("SchemaVersion"), DataType.Int4, net.schemaVersion());
        store.putGood(TagNames.server("HomeId"), DataType.String, v.homeIdHex());
        store.putGood(TagNames.server("LastConnect"), DataType.DateTime, Date.from(now));

        Set<String> keepNodes = new HashSet<>();
        List<TimestampRequest> requests = new ArrayList<>();
        for (ZWaveNode node : net.nodes()) {
            if (options.includes(node.nodeId())) {
                keepNodes.add(Integer.toString(node.nodeId()));
                requests.addAll(projectNode(node, now));
            }
        }
        for (String child : store.children(TagNames.NODES)) {
            if (!keepNodes.contains(child)) {
                store.remove(TagNames.NODES + "/" + child);
            }
        }
        putControllerStatistics(net.controllerStatistics());
        refreshHealth(now);
        store.putGood(TagNames.server("Connected"), DataType.Boolean, true);
        return requests;
    }

    synchronized void disconnected(String reason, Instant now) {
        connected = false;
        network = null;
        valuePaths.clear();
        pathIndex.clear();
        store.putGood(TagNames.server("Connected"), DataType.Boolean, false);
        store.putGood(TagNames.server("LastDisconnect"), DataType.DateTime, Date.from(now));
        store.putGood(TagNames.server("LastError"), DataType.String, reason);
        for (String path : store.tagsUnder(TagNames.NODES)) {
            store.setQuality(path, QualityCode.Bad_NotConnected);
        }
        for (String path : store.tagsUnder(TagNames.server(Diagnostics.STATISTICS))) {
            store.setQuality(path, QualityCode.Bad_NotConnected);
        }
    }

    synchronized void connectFailed(String reason) {
        store.putGood(TagNames.server("LastError"), DataType.String, reason);
    }

    /** Applies a timestamp lookup, unless the connection changed or the value moved on meanwhile. */
    synchronized void timestamp(TimestampRequest r, Instant ts) {
        if (r.generation() == generation && connected && ts != null) {
            store.replaceTimestamp(r.path(), r.placeholder(), Date.from(ts));
        }
    }

    // ---------------------------------------------------------------- events

    synchronized void event(ZWaveEvent e, Instant now) {
        if (!connected) {
            return;
        }
        events++;
        store.putGood(TagNames.server("EventsReceived"), DataType.Int8, events);
        store.putGood(TagNames.server("LastEventTime"), DataType.DateTime, Date.from(now));

        if (e instanceof ZWaveEvent.ValueChanged vc) {
            withNode(vc.nodeId(), node -> {
                String path = pathOf(vc.nodeId(), vc.value().id());
                if (vc.change() == ZWaveEvent.ValueChange.UPDATED && path != null) {
                    putValue(node, vc.value(), path, now);
                } else if (vc.change() != ZWaveEvent.ValueChange.UPDATED || included(vc.value())) {
                    projectNode(node, now);
                }
                if (isHealthValue(vc.value().id())) {
                    putInfo(node, now);
                }
            });
        } else if (e instanceof ZWaveEvent.ValueNotification vn) {
            withNode(vn.nodeId(), node -> {
                String path = pathOf(vn.nodeId(), vn.value().id());
                if (path != null) {
                    putValue(node, vn.value(), path, now);
                }
            });
        } else if (e instanceof ZWaveEvent.MetadataUpdated mu) {
            withNode(mu.nodeId(), node -> {
                String path = pathOf(mu.nodeId(), mu.value().id());
                if (path != null) {
                    ZWaveValue current = node.value(mu.value().id()).orElse(mu.value());
                    QualifiedValue old = store.get(path) != null ? store.get(path).value : null;
                    putValue(node, current, path, old != null && old.getTimestamp() != null
                            ? old.getTimestamp().toInstant() : now);
                } else if (included(mu.value())) {
                    projectNode(node, now);
                }
            });
        } else if (e instanceof ZWaveEvent.NodeStatusChanged sc) {
            withNode(sc.nodeId(), node -> {
                boolean deadChanged = (sc.status() == NodeStatus.DEAD) != (sc.oldStatus() == NodeStatus.DEAD);
                putInfo(node, now);
                if (deadChanged || sc.oldStatus() == NodeStatus.UNKNOWN) {
                    requalify(node);
                }
                refreshCounts(now);
            });
        } else if (e instanceof ZWaveEvent.NodeStatistics ns) {
            withNode(ns.nodeId(), node -> {
                putHealth(node, now);
                putStatistics(node);
            });
        } else if (e instanceof ZWaveEvent.ControllerStatistics cs) {
            putControllerStatistics(cs.statistics());
        } else if (e instanceof ZWaveEvent.Notification n) {
            withNode(n.nodeId(), node -> putEvent(node, n, now));
        } else if (e instanceof ZWaveEvent.InterviewCompleted ic) {
            withNode(ic.nodeId(), node -> putInfo(node, now));
        } else if (e instanceof ZWaveEvent.NodeReady r) {
            if (options.includes(r.nodeId())) {
                projectNode(r.node(), now);
            }
            refreshCounts(now);
        } else if (e instanceof ZWaveEvent.NodeAdded a) {
            if (options.includes(a.node().nodeId())) {
                projectNode(a.node(), now);
            }
            refreshCounts(now);
        } else if (e instanceof ZWaveEvent.NodeRemoved r) {
            unindex(valuePaths.remove(r.nodeId()));
            history.remove(commandFolder(r.nodeId()));
            store.remove(TagNames.node(r.nodeId()));
            refreshCounts(now);
        }
    }

    /** Recomputes SecondsSinceSeen, Overdue and the counts. Called every few seconds. */
    synchronized void refreshHealth(Instant now) {
        if (!connected || network == null) {
            return;
        }
        for (ZWaveNode node : network.nodes()) {
            if (options.includes(node.nodeId())) {
                putHealth(node, now);
            }
        }
        refreshCounts(now);
    }

    // ---------------------------------------------------------------- projection

    private interface NodeAction {
        void run(ZWaveNode node);
    }

    private void withNode(int nodeId, NodeAction action) {
        if (network == null || !options.includes(nodeId)) {
            return;
        }
        network.node(nodeId).ifPresent(action::run);
    }

    private String pathOf(int nodeId, ValueId id) {
        Map<ValueId, String> m = valuePaths.get(nodeId);
        return m != null ? m.get(id) : null;
    }

    private boolean included(ZWaveValue v) {
        return options.includeConfiguration() || v.id().commandClass() != CC_CONFIGURATION;
    }

    private static boolean isHealthValue(ValueId id) {
        return id.commandClass() == ZWaveNode.CC_BATTERY || id.commandClass() == ZWaveNode.CC_WAKE_UP;
    }

    /** (Re)builds one node's subtree, removing value tags it no longer has. */
    private List<TimestampRequest> projectNode(ZWaveNode node, Instant now) {
        String base = TagNames.node(node.nodeId());
        store.folder(base);
        putInfo(node, now);

        String cmd = base + "/" + COMMANDS;
        commandTags(cmd, NODE_TRIGGERS);
        if (store.get(cmd + "/PollValue") == null) {
            store.put(cmd + "/PollValue", DataType.String,
                    new BasicQualifiedValue("", QualityCode.Good, new Date()), WRITABLE);
        }
        restoreQuality(cmd);
        restoreQuality(base + "/" + Diagnostics.EVENTS);
        putStatistics(node);

        Map<ValueId, String> paths = assignPaths(node);
        Map<ValueId, String> previous = valuePaths.put(node.nodeId(), paths);
        unindex(previous);
        paths.forEach((id, p) -> pathIndex.put(p, Map.entry(node.nodeId(), id)));

        Set<String> keep = new HashSet<>();
        List<TimestampRequest> requests = new ArrayList<>();
        for (Map.Entry<ValueId, String> e : paths.entrySet()) {
            ZWaveValue v = node.value(e.getKey()).orElseThrow();
            String path = e.getValue();
            keep.add(path);
            if (!v.metadata().states().isEmpty()) {
                keep.add(path + TagNames.LABEL_SUFFIX);
            }
            boolean isNew = previous == null || !path.equals(previous.get(e.getKey()));
            Instant ts = now;
            var existing = store.get(path);
            if (!isNew && existing != null && existing.value.getTimestamp() != null) {
                ts = existing.value.getTimestamp().toInstant();
            }
            QualifiedValue qv = putValue(node, v, path, ts);
            if (isNew && !v.value().isJsonNull()) {
                requests.add(new TimestampRequest(generation, node.nodeId(), v.id(), path, qv));
            }
        }
        String infoPrefix = base + "/" + TagNames.INFO + "/";
        List<String> fixed = List.of(infoPrefix, cmd + "/", base + "/" + Diagnostics.STATISTICS + "/",
                base + "/" + Diagnostics.EVENTS + "/");
        for (String path : store.tagsUnder(base)) {
            if (fixed.stream().noneMatch(path::startsWith) && !keep.contains(path)) {
                store.remove(path);
            }
        }
        return requests;
    }

    /**
     * Gives every included value a unique path. Clashes after sanitising get a numeric suffix; a
     * path that is also a folder (the same property with and without keys) moves to
     * {@code <path>/_value}.
     */
    private Map<ValueId, String> assignPaths(ZWaveNode node) {
        String base = TagNames.node(node.nodeId()) + "/";
        List<ZWaveValue> values = new ArrayList<>(node.values());
        values.removeIf(v -> !included(v));
        values.sort(Comparator.comparing((ZWaveValue v) -> v.id().toString()));

        Map<ValueId, String> rel = new LinkedHashMap<>();
        Set<String> used = new HashSet<>();
        for (ZWaveValue v : values) {
            String p = TagNames.valuePath(v);
            String candidate = p;
            for (int i = 2; used.contains(candidate) || used.contains(candidate + TagNames.LABEL_SUFFIX); i++) {
                candidate = p + "_" + i;
            }
            used.add(candidate);
            rel.put(v.id(), candidate);
        }
        Set<String> folders = new HashSet<>();
        for (String p : rel.values()) {
            for (int i = p.indexOf('/'); i >= 0; i = p.indexOf('/', i + 1)) {
                folders.add(p.substring(0, i));
            }
        }
        Map<ValueId, String> out = new LinkedHashMap<>();
        for (Map.Entry<ValueId, String> e : rel.entrySet()) {
            String p = e.getValue();
            if (folders.contains(p)) {
                p = p + "/" + TagNames.VALUE_LEAF;
            }
            out.put(e.getKey(), base + p);
        }
        return out;
    }

    private QualifiedValue putValue(ZWaveNode node, ZWaveValue v, String path, Instant ts) {
        DataType type = ValueMapping.typeFor(v);
        QualityCode q = valueQuality(node);
        Date date = Date.from(ts);
        QualifiedValue qv = store.put(path, type,
                new BasicQualifiedValue(ValueMapping.convert(type, v.value()), q, date), props(v.metadata()));
        if (!v.metadata().states().isEmpty()) {
            store.put(path + TagNames.LABEL_SUFFIX, DataType.String,
                    new BasicQualifiedValue(v.stateLabel(), q, date), TagStore.NO_PROPS);
        }
        return qv;
    }

    private static Map<String, Object> props(ValueMetadata m) {
        Map<String, Object> p = new HashMap<>();
        if (m.unit() != null) {
            p.put("engUnit", m.unit());
        }
        if (m.min() != null) {
            p.put("engLow", m.min());
        }
        if (m.max() != null) {
            p.put("engHigh", m.max());
        }
        String doc = m.description() != null ? m.description() : m.label();
        if (doc != null) {
            p.put("documentation", doc);
        }
        if (m.label() != null) {
            p.put("tooltip", m.label());
        }
        p.put("readOnly", !m.writeable());
        return Map.copyOf(p);
    }

    private QualityCode valueQuality(ZWaveNode node) {
        if (!connected) {
            return QualityCode.Bad_NotConnected;
        }
        return node.status() == NodeStatus.DEAD ? QualityCode.Bad_Stale : QualityCode.Good;
    }

    /** Re-applies value quality to every value tag of a node (its status changed to or from dead). */
    private void requalify(ZWaveNode node) {
        QualityCode q = valueQuality(node);
        Map<ValueId, String> m = valuePaths.getOrDefault(node.nodeId(), Map.of());
        for (String path : m.values()) {
            store.setQuality(path, q);
            if (store.get(path + TagNames.LABEL_SUFFIX) != null) {
                store.setQuality(path + TagNames.LABEL_SUFFIX, q);
            }
        }
    }

    private void putInfo(ZWaveNode n, Instant now) {
        int id = n.nodeId();
        info(id, "NodeId", DataType.Int4, id);
        info(id, "Name", DataType.String, n.name() != null ? n.name() : "");
        info(id, "Location", DataType.String, n.location() != null ? n.location() : "");
        info(id, "DisplayName", DataType.String, n.displayName());
        info(id, "Product", DataType.String, n.label());
        info(id, "Manufacturer", DataType.String, n.manufacturer());
        info(id, "Description", DataType.String, n.productDescription());
        info(id, "FirmwareVersion", DataType.String, n.firmwareVersion());
        info(id, "Status", DataType.String, n.status().label());
        info(id, "StatusCode", DataType.Int4, n.status().code());
        info(id, "Ready", DataType.Boolean, n.ready());
        info(id, "IsListening", DataType.Boolean, n.listening());
        info(id, "IsSleeping", DataType.Boolean, n.isSleepingNode());
        info(id, "InterviewStage", DataType.String, n.interviewStage());
        info(id, "SecurityClass", DataType.String, n.highestSecurityClassName());
        if (n.hasCommandClass(ZWaveNode.CC_BATTERY)) {
            info(id, "Battery", DataType.Int4, n.batteryLevel().orElse(null));
        }
        if (n.hasCommandClass(ZWaveNode.CC_WAKE_UP)) {
            info(id, "WakeUpInterval", DataType.Int4, n.wakeUpIntervalSeconds().orElse(null));
        }
        putHealth(n, now);
    }

    private void putHealth(ZWaveNode n, Instant now) {
        int id = n.nodeId();
        info(id, "LastSeen", DataType.DateTime, n.lastSeen() != null ? Date.from(n.lastSeen()) : null);
        info(id, "SecondsSinceSeen", DataType.Int8, NodeHealth.secondsSinceSeen(n, now));
        info(id, "OverdueAfterSeconds", DataType.Int8,
                n.isSleepingNode()
                        ? NodeHealth.allowedSilence(n, options.overdueMargin(), options.overdueFallback()).getSeconds()
                        : -1L);
        boolean overdue = NodeHealth.isOverdue(n, now, options.overdueMargin(), options.overdueFallback());
        info(id, "Overdue", DataType.Boolean, overdue);
        // Online is the positive form, for alarms that fire on false (UDT "connected" members).
        info(id, "Online", DataType.Boolean, !overdue);
    }

    private void putStatistics(ZWaveNode n) {
        if (!options.statistics() || n.controllerNode()) {
            return;
        }
        String base = TagNames.node(n.nodeId()) + "/" + Diagnostics.STATISTICS + "/";
        for (Diagnostics.Stat st : Diagnostics.node(n.statistics())) {
            store.putGood(base + st.name(), st.type(), st.value());
        }
    }

    private void putControllerStatistics(JsonObject stats) {
        if (!options.statistics()) {
            return;
        }
        String base = TagNames.server(Diagnostics.STATISTICS) + "/";
        for (Diagnostics.Stat st : Diagnostics.controller(stats)) {
            store.putGood(base + st.name(), st.type(), st.value());
        }
    }

    /**
     * A CC {@code notification} event (Notification CC, Entry Control, Multilevel Switch start/stop,
     * ...): {@code Events/<CC>/<endpoint>/} holds the latest one's Label, Args (JSON) and Time, and a
     * Count that every event increments, so a tag change script or alarm sees repeats too.
     */
    private void putEvent(ZWaveNode node, ZWaveEvent.Notification n, Instant now) {
        String base = TagNames.node(node.nodeId()) + "/" + Diagnostics.EVENTS + "/"
                + TagNames.sanitize(Diagnostics.ccName(node, n.commandClass())) + "/"
                + (n.endpoint() != null ? n.endpoint() : 0) + "/";
        var count = store.get(base + "Count");
        long next = count != null && count.value.getValue() instanceof Long c ? c + 1 : 1;
        Date date = Date.from(now);
        store.put(base + "Label", DataType.String,
                new BasicQualifiedValue(Diagnostics.label(n.args()), QualityCode.Good, date), TagStore.NO_PROPS);
        store.put(base + "Args", DataType.String,
                new BasicQualifiedValue(n.args() != null ? n.args().toString() : "{}", QualityCode.Good, date),
                TagStore.NO_PROPS);
        store.put(base + "Time", DataType.DateTime, new BasicQualifiedValue(date, QualityCode.Good, date),
                TagStore.NO_PROPS);
        store.put(base + "Count", DataType.Int8, new BasicQualifiedValue(next, QualityCode.Good, date),
                TagStore.NO_PROPS);
    }

    private void refreshCounts(Instant now) {
        if (network == null) {
            return;
        }
        int nodes = 0;
        int overdue = 0;
        int dead = 0;
        for (ZWaveNode n : network.nodes()) {
            if (!options.includes(n.nodeId())) {
                continue;
            }
            nodes++;
            if (n.status() == NodeStatus.DEAD) {
                dead++;
            }
            if (NodeHealth.isOverdue(n, now, options.overdueMargin(), options.overdueFallback())) {
                overdue++;
            }
        }
        store.putGood(TagNames.server("NodeCount"), DataType.Int4, nodes);
        store.putGood(TagNames.server("OverdueCount"), DataType.Int4, overdue);
        store.putGood(TagNames.server("DeadCount"), DataType.Int4, dead);
    }

    private void info(int nodeId, String name, DataType type, Object value) {
        store.putGood(TagNames.info(nodeId, name), type, value);
    }

    // ---------------------------------------------------------------- for the provider

    Options options() {
        return options;
    }

    synchronized boolean isConnected() {
        return connected;
    }

    private void unindex(Map<ValueId, String> paths) {
        if (paths != null) {
            paths.values().forEach(pathIndex::remove);
        }
    }

    /** Command tags keep their (written) values but come back Good after a reconnect. */
    private void restoreQuality(String folder) {
        for (String path : store.tagsUnder(folder)) {
            store.setQuality(path, QualityCode.Good);
        }
    }

    /** The node and value behind a value tag path, or null when the path is not a value tag. */
    synchronized Target target(String path) {
        Map.Entry<Integer, ValueId> e = pathIndex.get(path);
        if (e == null || network == null) {
            return null;
        }
        ZWaveNode node = network.node(e.getKey()).orElse(null);
        ZWaveValue v = node != null ? node.value(e.getValue()).orElse(null) : null;
        return v == null ? null : new Target(e.getKey(), node, v, path);
    }

    /** The current node, if connected and included. */
    synchronized ZWaveNode node(int nodeId) {
        return network == null || !options.includes(nodeId) ? null : network.node(nodeId).orElse(null);
    }

    /** Ids of the included nodes, controller excluded. */
    synchronized List<Integer> nodeIds() {
        if (network == null) {
            return List.of();
        }
        return network.nodes().stream()
                .filter(n -> options.includes(n.nodeId()) && !n.controllerNode())
                .map(ZWaveNode::nodeId).toList();
    }

    /** The Commands folder of a node, or the root one for null. */
    static String commandFolder(Integer nodeId) {
        return nodeId == null ? COMMANDS : TagNames.node(nodeId) + "/" + COMMANDS;
    }

    synchronized void commandIssued(Integer nodeId, String text) {
        store.putGood(commandFolder(nodeId) + "/LastCommand", DataType.String, text);
    }

    synchronized void commandResult(Integer nodeId, String text) {
        String f = commandFolder(nodeId);
        if (store.get(f + "/LastResult") != null) {
            store.put(f + "/LastResult", DataType.String,
                    new BasicQualifiedValue(text, QualityCode.Good, new Date()), TagStore.NO_PROPS);
            store.putGood(f + "/LastResultTime", DataType.DateTime, new Date());
            Deque<Object[]> rows = history.computeIfAbsent(f, k -> new ArrayDeque<>());
            rows.addFirst(new Object[]{new Date(), text});
            while (rows.size() > HISTORY_SIZE) {
                rows.removeLast();
            }
            store.putGood(f + "/History", DataType.DataSet, historyDataset(f));
        }
    }

    /** Puts a command tag's written value (a trigger is reset to false afterwards by the caller). */
    synchronized void setCommandTag(String path, DataType type, Object value) {
        store.put(path, type, new BasicQualifiedValue(value, QualityCode.Good, new Date()), WRITABLE);
    }
}
