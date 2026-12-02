package com.kyvislabs.zwave.gateway;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonElement;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.kyvislabs.zwave.client.ZWaveClient;
import com.kyvislabs.zwave.client.model.NodeHealth;
import com.kyvislabs.zwave.client.model.SetValueResult;
import com.kyvislabs.zwave.client.model.ZWaveNode;

/**
 * {@code system.zwave.*}, gateway scope (Perspective, gateway and tag event scripts).
 *
 * <p>Value paths are relative to the node folder, exactly as in the tag tree:
 * {@code "Binary Switch/0/targetValue"}. Calls that would wait on a sleeping node return at once:
 * the driver queues the command until the node wakes, and the outcome lands in the node's
 * {@code Commands/LastResult} tag.
 */
public class ZWaveScriptModule {

    private static final long WAIT_SECONDS = 35;

    /** Names of the Z-Wave JS tag providers running on this gateway. */
    public List<String> getProviders() {
        return ZWaveProviderRegistry.names();
    }

    /** Every node: id, name, location, product, status, ready, sleeping, battery, lastSeen, overdue. */
    public List<Map<String, Object>> getNodes(String provider) {
        ZWaveTagProvider p = ZWaveProviderRegistry.require(provider);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int id : p.projector().nodeIds()) {
            out.add(describe(p, p.projector().node(id)));
        }
        return out;
    }

    public Map<String, Object> getNode(String provider, int nodeId) {
        ZWaveTagProvider p = ZWaveProviderRegistry.require(provider);
        return describe(p, requireNode(p, nodeId));
    }

    /**
     * Writes a value. Returns the device's answer: "SUCCESS", "SUCCESS_UNSUPERVISED", "WORKING", or
     * "QUEUED" for a sleeping node. Raises on refusal (FAIL, INVALID_VALUE, …), a read-only or unknown
     * value, or a timeout.
     */
    public String setValue(String provider, int nodeId, String path, Object value) throws Exception {
        ZWaveTagProvider p = ZWaveProviderRegistry.require(provider);
        NetworkProjector.Target t = requireTarget(p, nodeId, path);
        if (!t.value().metadata().writeable()) {
            throw new IllegalArgumentException(path + " on node " + nodeId + " is read-only");
        }
        JsonElement json = ValueMapping.toJson(t.value(), value);
        String full = TagNames.node(nodeId) + "/" + path;
        var future = p.writer().write(full, value);
        if (WriteHandler.isAsleep(t.node())) {
            return "QUEUED";
        }
        var q = future.get(WAIT_SECONDS, TimeUnit.SECONDS);
        if (q.isGood()) {
            return q.equals(QualityCode.Good_WritePending) ? "WORKING" : "SUCCESS";
        }
        throw new IllegalStateException("Writing " + json + " to " + path + " on node " + nodeId + " failed: " + q);
    }

    /** Asks the device for a value now and returns it (waits up to 35 s; None for a sleeping node). */
    public Object pollValue(String provider, int nodeId, String path) throws Exception {
        ZWaveTagProvider p = ZWaveProviderRegistry.require(provider);
        NetworkProjector.Target t = requireTarget(p, nodeId, path);
        if (WriteHandler.isAsleep(t.node())) {
            p.writer().run(nodeId, "PollValue", path);
            return null;
        }
        JsonElement v = unwrap(() -> p.requireClient()
                .pollValue(nodeId, t.value().id(), Duration.ofSeconds(30)).get(WAIT_SECONDS, TimeUnit.SECONDS));
        return ValueMapping.convert(ValueMapping.typeFor(t.value()), v);
    }

    /** Pings a node; true if it answered (waits up to 35 s). */
    public boolean ping(String provider, int nodeId) throws Exception {
        ZWaveTagProvider p = ZWaveProviderRegistry.require(provider);
        requireNode(p, nodeId);
        return unwrap(() -> p.requireClient().ping(nodeId, Duration.ofSeconds(30)).get(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    /** Re-reads every value of a node. Returns at once; sleeping nodes refresh when they wake. */
    public void refreshValues(String provider, int nodeId) {
        ZWaveTagProvider p = ZWaveProviderRegistry.require(provider);
        requireNode(p, nodeId);
        check(p.writer().run(nodeId, "RefreshValues", null));
    }

    /** refreshValues on every node. Returns at once. */
    public void refreshAll(String provider) {
        check(ZWaveProviderRegistry.require(provider).writer().run(null, "RefreshAll", null));
    }

    /** The node's raw Z-Wave JS state as JSON text. */
    public String dumpNode(String provider, int nodeId) {
        ZWaveTagProvider p = ZWaveProviderRegistry.require(provider);
        return p.requireClient().rawNodeState(nodeId).map(Object::toString)
                .orElseThrow(() -> new IllegalArgumentException("No node " + nodeId));
    }

    // ---------------------------------------------------------------- helpers

    private static ZWaveNode requireNode(ZWaveTagProvider p, int nodeId) {
        p.requireClient();
        ZWaveNode n = p.projector().node(nodeId);
        if (n == null) {
            throw new IllegalArgumentException("No node " + nodeId + " on provider " + p.getName());
        }
        return n;
    }

    private static NetworkProjector.Target requireTarget(ZWaveTagProvider p, int nodeId, String path) {
        requireNode(p, nodeId);
        NetworkProjector.Target t = p.projector().target(TagNames.node(nodeId) + "/" + path);
        if (t == null) {
            throw new IllegalArgumentException("No value '" + path + "' on node " + nodeId
                    + " (use the path under Nodes/" + nodeId + "/, e.g. 'Binary Switch/0/targetValue')");
        }
        return t;
    }

    private static void check(QualityCode q) {
        if (!q.isGood()) {
            throw new IllegalStateException("Command failed: " + q);
        }
    }

    private interface Call<T> {
        T get() throws Exception;
    }

    private static <T> T unwrap(Call<T> c) throws Exception {
        try {
            return c.get();
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception ex ? ex : e;
        }
    }

    private static Map<String, Object> describe(ZWaveTagProvider p, ZWaveNode n) {
        Map<String, Object> m = new LinkedHashMap<>();
        Instant now = Instant.now();
        var o = p.projector().options();
        m.put("nodeId", n.nodeId());
        m.put("name", n.name());
        m.put("location", n.location());
        m.put("product", n.label());
        m.put("manufacturer", n.manufacturer());
        m.put("status", n.status().label());
        m.put("ready", n.ready());
        m.put("isSleeping", n.isSleepingNode());
        m.put("battery", n.batteryLevel().orElse(null));
        m.put("wakeUpInterval", n.wakeUpIntervalSeconds().orElse(null));
        m.put("lastSeen", n.lastSeen() != null ? Date.from(n.lastSeen()) : null);
        m.put("overdue", NodeHealth.isOverdue(n, now, o.overdueMargin(), o.overdueFallback()));
        return m;
    }
}
