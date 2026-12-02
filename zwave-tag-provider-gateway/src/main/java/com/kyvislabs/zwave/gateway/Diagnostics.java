package com.kyvislabs.zwave.gateway;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.kyvislabs.zwave.client.ZWaveJson;
import com.kyvislabs.zwave.client.model.ZWaveNode;
import com.kyvislabs.zwave.client.model.ZWaveValue;

/**
 * Maps the driver's statistics and CC notification events to tag values. Pure functions, so
 * NetworkProjector stays about the tree.
 */
final class Diagnostics {

    static final String STATISTICS = "Statistics";
    static final String EVENTS = "Events";

    /** One statistics tag. A null value means the driver hasn't reported it (yet). */
    record Stat(String name, DataType type, Object value) {
    }

    private Diagnostics() {
    }

    // ---------------------------------------------------------------- statistics

    /**
     * A node's statistics. The set of tags is fixed, so UDTs and alarms can bind to them before
     * the first report: counters, RTT (ms), RSSI (dBm) and the last working route.
     */
    static List<Stat> node(JsonObject s) {
        List<Stat> out = new ArrayList<>();
        out.add(counter("CommandsTX", s, "commandsTX"));
        out.add(counter("CommandsRX", s, "commandsRX"));
        out.add(counter("CommandsDroppedTX", s, "commandsDroppedTX"));
        out.add(counter("CommandsDroppedRX", s, "commandsDroppedRX"));
        out.add(counter("TimeoutResponse", s, "timeoutResponse"));
        out.add(new Stat("RTT", DataType.Float8, ZWaveJson.decimal(s, "rtt")));
        out.add(new Stat("RSSI", DataType.Float8, rssi(ZWaveJson.element(s, "rssi"))));
        out.add(new Stat("Route", DataType.String, route(ZWaveJson.object(s, "lwr"))));
        return out;
    }

    /** The controller's statistics, plus one BackgroundRSSI tag per channel it reports. */
    static List<Stat> controller(JsonObject s) {
        List<Stat> out = new ArrayList<>();
        for (String[] f : new String[][]{
                {"MessagesTX", "messagesTX"}, {"MessagesRX", "messagesRX"},
                {"MessagesDroppedTX", "messagesDroppedTX"}, {"MessagesDroppedRX", "messagesDroppedRX"},
                {"NAK", "NAK"}, {"CAN", "CAN"}, {"TimeoutACK", "timeoutACK"},
                {"TimeoutResponse", "timeoutResponse"}, {"TimeoutCallback", "timeoutCallback"}}) {
            out.add(counter(f[0], s, f[1]));
        }
        JsonObject bg = ZWaveJson.object(s, "backgroundRSSI");
        if (bg != null) {
            for (Map.Entry<String, JsonElement> e : bg.entrySet()) {
                if (e.getKey().startsWith("channel") && e.getValue().isJsonObject()) {
                    String ch = e.getKey().substring("channel".length());
                    out.add(new Stat("BackgroundRSSI/Channel" + ch, DataType.Float8,
                            rssi(ZWaveJson.element(e.getValue().getAsJsonObject(), "average"))));
                }
            }
        }
        return out;
    }

    private static Stat counter(String name, JsonObject s, String key) {
        return new Stat(name, DataType.Int8, ZWaveJson.longValue(s, key));
    }

    /** dBm, or null for the driver's markers 125 (no signal), 126 (saturated), 127 (not available). */
    static Double rssi(JsonElement e) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        double v = e.getAsDouble();
        return v >= 125 ? null : v;
    }

    /** "direct, 100k" or "via 38 → 12, 40k" from a route ({@code lwr}/{@code nlwr}); "" if unknown. */
    static String route(JsonObject lwr) {
        if (lwr == null) {
            return "";
        }
        JsonArray reps = lwr.has("repeaters") && lwr.get("repeaters").isJsonArray()
                ? lwr.getAsJsonArray("repeaters") : new JsonArray();
        StringBuilder sb = new StringBuilder();
        if (reps.size() == 0) {
            sb.append("direct");
        } else {
            sb.append("via ");
            for (int i = 0; i < reps.size(); i++) {
                sb.append(i > 0 ? " → " : "").append(reps.get(i).getAsString());
            }
        }
        Integer rate = ZWaveJson.integer(lwr, "protocolDataRate");
        String r = rate == null ? null : switch (rate) {
            case 1 -> "9.6k";
            case 2 -> "40k";
            case 3 -> "100k";
            case 4 -> "100k LR";
            default -> null;
        };
        if (r != null) {
            sb.append(", ").append(r);
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- notification events

    private static final Map<Integer, String> CC_NAMES = Map.of(
            38, "Multilevel Switch", 91, "Central Scene", 111, "Entry Control", 113, "Notification",
            115, "Powerlevel", 135, "Indicator");

    /** The command class's name as the node's values spell it, else a known name, else "CC <id>". */
    static String ccName(ZWaveNode node, int cc) {
        for (ZWaveValue v : node.values()) {
            if (v.id().commandClass() == cc && v.commandClassName() != null) {
                return v.commandClassName();
            }
        }
        return CC_NAMES.getOrDefault(cc, "CC " + cc);
    }

    /**
     * A one-line description of a {@code notification} event's args, e.g. "Access Control: Keypad
     * unlock operation". Falls back to the args as JSON.
     */
    static String label(JsonObject args) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("label", "eventLabel", "eventTypeLabel", "dataTypeLabel", "direction")) {
            String s = ZWaveJson.string(args, k);
            if (s != null && !s.isBlank()) {
                parts.add(s.strip());
            }
        }
        if (parts.isEmpty()) {
            return args == null ? "" : args.toString();
        }
        return String.join(": ", parts);
    }
}
