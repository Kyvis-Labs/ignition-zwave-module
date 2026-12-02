package com.kyvislabs.zwave.client.model;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kyvislabs.zwave.client.ZWaveJson;

/**
 * A node as the client currently knows it. The client's dispatcher thread is the only writer; other
 * threads may read at any time (fields are volatile, values sit in a concurrent map).
 */
public final class ZWaveNode {

    public static final int CC_BATTERY = 128;
    public static final int CC_WAKE_UP = 132;

    private final int nodeId;
    private final Map<ValueId, ZWaveValue> values = new ConcurrentHashMap<>();

    private volatile JsonObject rawState;
    private volatile String name;
    private volatile String location;
    private volatile String label;
    private volatile String manufacturer;
    private volatile String productDescription;
    private volatile Integer manufacturerId;
    private volatile Integer productType;
    private volatile Integer productId;
    private volatile String firmwareVersion;
    private volatile NodeStatus status = NodeStatus.UNKNOWN;
    private volatile boolean ready;
    private volatile boolean listening;
    private volatile boolean frequentListening;
    private volatile boolean controllerNode;
    private volatile String interviewStage;
    private volatile int highestSecurityClass = -1;
    private volatile Instant lastSeen;
    private volatile JsonObject statistics;

    public ZWaveNode(int nodeId) {
        this.nodeId = nodeId;
    }

    /** Builds a node from one entry of {@code state.nodes} (also the {@code nodeState} of a ready event). */
    public static ZWaveNode fromState(JsonObject o) {
        ZWaveNode n = new ZWaveNode(ZWaveJson.integer(o, "nodeId", -1));
        n.applyState(o);
        return n;
    }

    /** Replaces everything with a fresh node state dump, values included. */
    public void applyState(JsonObject o) {
        rawState = o;
        name = blankToNull(ZWaveJson.string(o, "name"));
        location = blankToNull(ZWaveJson.string(o, "location"));
        label = ZWaveJson.string(o, "label");
        JsonObject dc = ZWaveJson.object(o, "deviceConfig");
        manufacturer = ZWaveJson.string(dc, "manufacturer");
        productDescription = ZWaveJson.string(dc, "description");
        manufacturerId = ZWaveJson.integer(o, "manufacturerId");
        productType = ZWaveJson.integer(o, "productType");
        productId = ZWaveJson.integer(o, "productId");
        firmwareVersion = ZWaveJson.string(o, "firmwareVersion");
        status = NodeStatus.fromCode(ZWaveJson.integer(o, "status"));
        ready = ZWaveJson.bool(o, "ready", false);
        listening = ZWaveJson.bool(o, "isListening", false);
        frequentListening = isTruthy(ZWaveJson.element(o, "isFrequentListening"));
        controllerNode = ZWaveJson.bool(o, "isControllerNode", false);
        interviewStage = ZWaveJson.string(o, "interviewStage");
        highestSecurityClass = ZWaveJson.integer(o, "highestSecurityClass", -1);
        Instant seen = ZWaveJson.instant(o, "lastSeen");
        if (seen == null) {
            seen = ZWaveJson.instant(ZWaveJson.object(o, "statistics"), "lastSeen");
        }
        lastSeen = seen;
        statistics = ZWaveJson.object(o, "statistics");
        values.clear();
        if (o.has("values") && o.get("values").isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray("values")) {
                if (e.isJsonObject()) {
                    ZWaveValue v = ZWaveValue.fromState(e.getAsJsonObject());
                    values.put(v.id(), v);
                }
            }
        }
    }

    private static boolean isTruthy(JsonElement e) {
        // isFrequentListening is false or a string ("250ms"/"1000ms") in Z-Wave JS.
        if (e == null) {
            return false;
        }
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean()) {
            return e.getAsBoolean();
        }
        return e.isJsonPrimitive() && !e.getAsString().isEmpty();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    // ---- mutation (dispatcher thread only) ----

    public void putValue(ZWaveValue v) {
        values.put(v.id(), v);
    }

    public ZWaveValue removeValue(ValueId id) {
        return values.remove(id);
    }

    public void setStatus(NodeStatus status) {
        this.status = status;
    }

    public void setReady(boolean ready) {
        this.ready = ready;
    }

    public void setInterviewStage(String stage) {
        this.interviewStage = stage;
    }

    /** Moves LastSeen forward only; out-of-order or older reports are ignored. */
    public void seen(Instant at) {
        if (at != null && (lastSeen == null || at.isAfter(lastSeen))) {
            lastSeen = at;
        }
    }

    /** Replaces the node's statistics (a {@code statistics updated} event carries the full set). */
    public void setStatistics(JsonObject stats) {
        if (stats != null) {
            statistics = stats;
        }
    }

    // ---- reads ----

    /** The driver's statistics for this node (commandsTX, rtt, rssi, lwr, …), or null. */
    public JsonObject statistics() {
        return statistics;
    }


    public int nodeId() {
        return nodeId;
    }

    public Optional<ZWaveValue> value(ValueId id) {
        return Optional.ofNullable(values.get(id));
    }

    public Collection<ZWaveValue> values() {
        return List.copyOf(values.values());
    }

    public boolean hasCommandClass(int cc) {
        return values.keySet().stream().anyMatch(id -> id.commandClass() == cc);
    }

    /** Battery level in percent, from Battery CC {@code level} on endpoint 0. */
    public Optional<Integer> batteryLevel() {
        return intValue(ValueId.of(CC_BATTERY, 0, "level"));
    }

    /** Wake Up interval in seconds, or empty for nodes without Wake Up CC. */
    public Optional<Integer> wakeUpIntervalSeconds() {
        return intValue(ValueId.of(CC_WAKE_UP, 0, "wakeUpInterval"));
    }

    private Optional<Integer> intValue(ValueId id) {
        ZWaveValue v = values.get(id);
        if (v == null || !v.value().isJsonPrimitive() || !v.value().getAsJsonPrimitive().isNumber()) {
            return Optional.empty();
        }
        return Optional.of(v.value().getAsInt());
    }

    /** A sleeping (battery) node: neither always listening nor frequently listening. */
    public boolean isSleepingNode() {
        return !listening && !frequentListening && !controllerNode;
    }

    /** Name if set, else "Node &lt;id&gt;". */
    public String displayName() {
        return name != null ? name : "Node " + nodeId;
    }

    public JsonObject rawState() {
        return rawState;
    }

    public String name() {
        return name;
    }

    public String location() {
        return location;
    }

    public String label() {
        return label;
    }

    public String manufacturer() {
        return manufacturer;
    }

    public String productDescription() {
        return productDescription;
    }

    public Integer manufacturerId() {
        return manufacturerId;
    }

    public Integer productType() {
        return productType;
    }

    public Integer productId() {
        return productId;
    }

    public String firmwareVersion() {
        return firmwareVersion;
    }

    public NodeStatus status() {
        return status;
    }

    public boolean ready() {
        return ready;
    }

    public boolean listening() {
        return listening;
    }

    public boolean frequentListening() {
        return frequentListening;
    }

    public boolean controllerNode() {
        return controllerNode;
    }

    public String interviewStage() {
        return interviewStage;
    }

    public int highestSecurityClass() {
        return highestSecurityClass;
    }

    /** Z-Wave JS SecurityClass name for {@link #highestSecurityClass()}. */
    public String highestSecurityClassName() {
        return switch (highestSecurityClass) {
            case -1 -> "None";
            case 0 -> "S2_Unauthenticated";
            case 1 -> "S2_Authenticated";
            case 2 -> "S2_AccessControl";
            case 7 -> "S0_Legacy";
            default -> "Unknown (" + highestSecurityClass + ")";
        };
    }

    public Instant lastSeen() {
        return lastSeen;
    }

    @Override
    public String toString() {
        return "Node " + nodeId + " (" + displayName() + ", " + status.label() + ")";
    }
}
