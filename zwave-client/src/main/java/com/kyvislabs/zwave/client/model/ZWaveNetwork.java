package com.kyvislabs.zwave.client.model;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kyvislabs.zwave.client.ZWaveJson;

/** The network from one {@code start_listening} result, kept current by events. */
public final class ZWaveNetwork {

    private final ServerVersion version;
    private final int schemaVersion;
    private final JsonObject controller;
    private final Map<Integer, ZWaveNode> nodes = new ConcurrentHashMap<>();
    private volatile JsonObject controllerStatistics;

    public ZWaveNetwork(ServerVersion version, int schemaVersion, JsonObject state) {
        this.version = version;
        this.schemaVersion = schemaVersion;
        this.controller = ZWaveJson.object(state, "controller");
        this.controllerStatistics = ZWaveJson.object(controller, "statistics");
        if (state != null && state.has("nodes") && state.get("nodes").isJsonArray()) {
            for (JsonElement e : state.getAsJsonArray("nodes")) {
                if (e.isJsonObject()) {
                    ZWaveNode n = ZWaveNode.fromState(e.getAsJsonObject());
                    nodes.put(n.nodeId(), n);
                }
            }
        }
    }

    public ServerVersion version() {
        return version;
    }

    public int schemaVersion() {
        return schemaVersion;
    }

    public JsonObject controller() {
        return controller;
    }

    public long homeId() {
        Long id = ZWaveJson.longValue(controller, "homeId");
        return id != null ? id : version.homeId();
    }

    public Optional<ZWaveNode> node(int nodeId) {
        return Optional.ofNullable(nodes.get(nodeId));
    }

    /** All nodes, ordered by id. */
    public List<ZWaveNode> nodes() {
        return nodes.values().stream().sorted(Comparator.comparingInt(ZWaveNode::nodeId)).toList();
    }

    public Collection<Integer> nodeIds() {
        return List.copyOf(nodes.keySet());
    }

    /** The controller's statistics (messagesTX, NAK, timeoutACK, backgroundRSSI, …), or null. */
    public JsonObject controllerStatistics() {
        return controllerStatistics;
    }

    // dispatcher thread only
    public void setControllerStatistics(JsonObject stats) {
        if (stats != null) {
            controllerStatistics = stats;
        }
    }

    public void putNode(ZWaveNode node) {
        nodes.put(node.nodeId(), node);
    }

    public ZWaveNode removeNode(int nodeId) {
        return nodes.remove(nodeId);
    }
}
